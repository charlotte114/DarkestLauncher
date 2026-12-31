// 仅用于 :nx 内已校验的 ARM64 引擎。只替换可写的分发表项，绝不改指令或映射权限。
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <jni.h>
#ifdef __ANDROID__
#include <android/log.h>
#else
// 供 battle_events_test.c 在 Linux 宿主机直接编译。
#include <stdio.h>
#include <stdarg.h>
#define ANDROID_LOG_WARN 5
static int __android_log_print(int prio, const char *tag, const char *fmt, ...) {
    (void)prio; (void)tag;
    va_list ap;
    va_start(ap, fmt);
    int r = vfprintf(stderr, fmt, ap);
    va_end(ap);
    return r;
}
#endif
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <sys/eventfd.h>
#include <time.h>
#include <unistd.h>
#include "raid_actions.h"

#define JNI(name) Java_moe_ddlauncher_battle_BattleEvents_##name
#define FORMAT_SLOT 0x119d068  // NSO 的 vsnprintf 导入，PLT 0xe65a20
#define STATE_FORMAT 0xef1bc8  // Battle: state change to %s, (from %s). %d
#define RAID_READY_FORMAT 0xebda77 // as_raid_start_done_loading - RaidStartDoneLoading() %f
#define RAID_DELETE_SLOT 0x1186ff0 // RaidDisplay 虚表 +8，离开副本时由 0x8dc5c4 调用
#define RAID_DELETE_CALL 0xd504f0
#define UPDATE_SLOT 0x1187040  // RaidDisplay::Update，仅单次提交期间接入
#define UPDATE_CALL 0xd54370
#define PANEL_VTABLE 0x11835c8  // Panel_Banner::ShowBattle 的技能点击回调 (std::function<void()>)
#define PANEL_SLOT (PANEL_VTABLE + 0x30)
#define PANEL_CALL 0xd00ee0
#define VIEW_VTABLE 0x1183848
#define UNPROJECT_SLOT (VIEW_VTABLE + 0x30) // Panel_DungeonView::ScreenToWorld
#define UNPROJECT_CALL 0xd0a050
#define MONSTER_HOVER_RETURN 0xd5cc7c // 仅怪物悬停命中测试，非点击处理
#define AREA_FORMAT 0xea2628        // move to area '%.4s', tile %d
#define TILE_FORMAT 0xec48aa        // Moved onto areatile %d
#define CONTROL_FORMAT 0xec94e2     // DungeonController: Entering State '%s'.
#define INPUT_FORMAT 0xea6fb9       // DungeonController: m_IsInputActive=%d
#define CAMP_INTRO_SLOT 0x1181880  // Overlay_Camp::Intro 完成，阶段 1 → 2
#define CAMP_INTRO_CALL 0xce4ed0
#define CAMP_MEAL_SLOT 0x11819f0   // 就餐卷轴退场，阶段 3 → 4
#define CAMP_MEAL_CALL 0xce4d10
#define CAMP_RESUME_SLOT 0x1181a80 // 营地技能演出结束，休整面板重新出现
#define CAMP_RESUME_CALL 0xce4230
#define CAMP_OUTRO_SLOT 0x1181c00  // Overlay_Camp::Outro 完成，已清阶段并判定夜袭
#define CAMP_OUTRO_CALL 0xce2ea0
#define CAMP_SKILL_FORMAT 0xed840f // /camp/skill/%s，营地技能结算提示
#define TORCH_SLOT 0x1180060        // LightTorchOverlay::LoadAssets 的 TorchModifiedEvent 监听者
#define TORCH_CALL 0xcbefa0
#define LIGHT_VTABLE 0x117fdd0
#define LIGHT_SLOT (LIGHT_VTABLE + 0x30) // LightTorchOverlay::Render，仅用户点击减光时挂一次
#define LIGHT_CALL 0xcbbf40
#define PROP_SLOT 0x116c9b8         // Prop / DoorProp 的激活状态 setter，虚表 +0x50
#define DOOR_SLOT 0x116cb48
#define PROP_CALL 0xb87870

// 原函数和 eventfd 与 NSO 同寿命；窗口重建不关闭可能仍被游戏线程使用的写端。
static uintptr_t base;
static int (*format)(char *, size_t, const char *, void *);
static void (*select_skill)(void *);
static void (*delete_raid_display)(void *);
static void (*camp_intro)(void *);
static void (*camp_meal)(void *);
static void (*camp_resume)(void *);
static void (*camp_outro)(void *);
static int (*torch_modified)(void *, void *);
static void (*set_active)(void *, int);
static int events = -1;
static int transfer[2];
static atomic_uint serial;
// 高 32 位为选技请求的源版本，低 32 位为该次 Update 完成后的通知版本。
static atomic_uint_fast64_t selection_versions;
static atomic_uint_fast64_t dim_request;
static void (*update_raid)(void *, float);
static struct { Request action; uint32_t version, start; } pending;
enum { IDLE, FILLING, READY, CLAIMED };
static atomic_int pending_state;
static atomic_uint_fast64_t hover_position;
typedef struct { float x, y; } ScreenPoint;
typedef struct { float x, y, z; } WorldPoint;
static WorldPoint (*unproject)(void *, const ScreenPoint *);
static uint32_t millis(void);
static void (*render_light)(void *, const void *, const void *, void *);

static uint32_t reject_log_ms;
// 拒绝原因写入 logcat（随 live-nx.log 采集）。重试期间每 10s 最多一条，接入成功后清零。
static void log_reject(const char *reason, uintptr_t a, uintptr_t b) {
    uint32_t now = millis();
    if (reject_log_ms != 0 && (uint32_t)(now - reject_log_ms) < 10000u) return;
    reject_log_ms = now;
    __android_log_print(ANDROID_LOG_WARN, "dd-battle",
        "battle install rejected: %s (0x%" PRIxPTR ", 0x%" PRIxPTR ")", reason, a, b);
}

static void notify_event(bool selected, uint32_t source) {
    int saved = errno;
    uint32_t version = atomic_fetch_add_explicit(&serial, 1, memory_order_release) + 1;
    if (selected) atomic_store(&selection_versions, ((uint64_t)source << 32) | version);
    // 不在引擎线程调用 Java、分配对象或等待消费者。eventfd 自行合并突发通知。
    while (eventfd_write(events, 1) < 0 && errno == EINTR) {}
    errno = saved;
}

static void notify(void) { notify_event(false, 0); }

// 普通通知返回传入的版本。只有本次已分派的战斗选技 / 移动能关联松手方向。
JNIEXPORT jint JNICALL JNI(selectionSource)(JNIEnv *env, jobject self, jint version) {
    (void)env; (void)self;
    uint64_t pair = atomic_load(&selection_versions);
    return (uint32_t)pair == (uint32_t)version ? (jint)(pair >> 32) : version;
}

static int on_format(char *dst, size_t size, const char *fmt, void *args) {
    int result = format(dst, size, fmt, args);
    // 只识别引擎固定的格式串地址。副本加载完成独立于战斗；bs_none 标记战斗的边界。
    // 进入、离开 29/30 都有通知，演出中的其它变化无须读快照。
    uintptr_t id = (uintptr_t)fmt - base;
    if (result > 0 && (size_t)result < size &&
        (id == RAID_READY_FORMAT || id == AREA_FORMAT || id == TILE_FORMAT ||
         id == CONTROL_FORMAT || id == INPUT_FORMAT || id == CAMP_SKILL_FORMAT || (id == STATE_FORMAT &&
          (strstr(dst, "bs_turn_select_") || strstr(dst, "bs_none"))))) notify();
    return result;
}

// 中央区域原版触摸不受侧栏影响。
static void on_select(void *closure) {
    select_skill(closure);
    notify(); // 同一回合换技能或取消可能仍然处于 30，不会触发状态迁移。
}

static void on_raid_delete(void *display) {
    delete_raid_display(display);
    notify(); // 副本对象已释放，不保存或再访问 display。包括从副本直接退回主菜单。
}

// 扎营全程可能都在 bs_none。监听各阶段回调，不能用点击休息的时刻推算恢复时间。
static void on_camp_intro(void *closure) {
    camp_intro(closure);
    notify();
}

static void on_camp_meal(void *closure) {
    camp_meal(closure);
    notify();
}

static void on_camp_resume(void *closure) {
    camp_resume(closure);
    notify();
}

static void on_camp_outro(void *closure) {
    camp_outro(closure);
    notify();
}

static int on_torch(void *closure, void *event) {
    int result = torch_modified(closure, event);
    notify();
    return result;
}

static void on_active(void *prop, int active) {
    // 只过滤 setter 的真实边沿，不在 Update/Draw 上查询队伍或遍历地图。
    unsigned char *bytes = prop;
    unsigned char before = bytes[0x121];
    set_active(prop, active);
    if (before != bytes[0x121]) notify();
}

static uintptr_t locate(void) {
    FILE *maps = fopen("/proc/self/maps", "re");
    if (!maps) return 0;
    char line[512], perm[5];
    uintptr_t start, end, candidate = 0, found = 0;
    while (fgets(line, sizeof(line), maps)) {
        if (sscanf(line, "%" SCNxPTR "-%" SCNxPTR " %4s", &start, &end, perm) != 3) continue;
        // 真机 text 映射为 r-xp（0xe67000）；部分 native bridge 环境把 text+rodata
        // 合并映射为 r--p（0x110a000），侧栏只改可写数据段槽位，不写代码页，两者皆可。
        int ok_perm = !strcmp(perm, "r-xp") || !strcmp(perm, "r--p");
        if (ok_perm && (end - start == 0xe67000 || end - start == 0x110a000) && !strchr(line, '/') &&
            !memcmp((void *)start, "\x01\0\0\0\x5c\x70\xe6\0", 8)) candidate = start;
        if (candidate && start == candidate + 0x110a000 && !strcmp(perm, "rw-p") &&
            end >= candidate + 0xb1a8cdec) {
            found = candidate;
            break;
        }
    }
    fclose(maps);
    return found;
}

// 常驻事件槽在工作线程串行安装/还原；单次减光槽可由界面取消或引擎消费。只替换预期值。
static int swap(uintptr_t at, uintptr_t old, uintptr_t next) {
    return __atomic_compare_exchange_n((uintptr_t *)at, &old, next, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
}

// 触摸后端没有独立的 HOVER，CANCEL 也可能产生松开事件。因此在手指停留期间，
// 只给原版怪物悬停检测传入局部坐标副本。引擎自行命中、显示属性和本次攻击预估；
// 不改全局指针位置或按键，不读战斗对象，不产生触点。其他投影调用原样透传。
static WorldPoint project_cursor(void *view, const ScreenPoint *cursor, uintptr_t caller) {
    if (caller == base + MONSTER_HOVER_RETURN) {
        uint64_t p = atomic_load_explicit(&hover_position, memory_order_acquire);
        if (p && (p >> 32) == atomic_load_explicit(&serial, memory_order_acquire)) {
            ScreenPoint aim = { (float)(uint16_t)p, (float)(uint16_t)(p >> 16) };
            return unproject(view, &aim);
        }
    }
    return unproject(view, cursor);
}

static WorldPoint on_unproject(void *view, const ScreenPoint *cursor) {
    uintptr_t caller = (uintptr_t)__builtin_extract_return_addr(__builtin_return_address(0));
    return project_cursor(view, cursor, caller);
}

static void end_hover(void) {
    atomic_store(&hover_position, 0);
    swap(base + UNPROJECT_SLOT, (uintptr_t)on_unproject, (uintptr_t)unproject);
}

JNIEXPORT jboolean JNICALL JNI(hover)(JNIEnv *env, jobject self, jint version, jint x, jint y) {
    (void)env; (void)self;
    // previewX 按实际画布校验，原生入口另限最大宽屏 1080 × 2.4，两侧各留 40。
    if (!base || x < 40 || x > 2552 || y < 165 || y > 697 ||
        (uint32_t)version != atomic_load(&serial) ||
        __atomic_load_n((uintptr_t *)(base + PANEL_SLOT), __ATOMIC_ACQUIRE) != (uintptr_t)on_select ||
        *(const uint32_t *)(base + MONSTER_HOVER_RETURN - 4) != 0xd63f0100 || // blr x8
        *(const uint32_t *)(base + MONSTER_HOVER_RETURN) != 0xf9482ee0) return JNI_FALSE;
    uint_fast64_t empty = 0, p = ((uint64_t)(uint32_t)version << 32) | ((uint32_t)y << 16) | (uint32_t)x;
    if (!atomic_compare_exchange_strong(&hover_position, &empty, p)) return JNI_FALSE;
    if (swap(base + UNPROJECT_SLOT, (uintptr_t)unproject, (uintptr_t)on_unproject)) return JNI_TRUE;
    atomic_compare_exchange_strong(&hover_position, &p, 0);
    return JNI_FALSE;
}

JNIEXPORT void JNICALL JNI(endHover)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    if (base) end_hover();
}

// 0x8f1198–0x8f12c0 把主键状态转成当帧的按下、持续、释放。原版按钮队列清空后
// 这些标记仍能识别同帧输入。0x964208 检查显示过渡。不要把双击计时当成冷却。
static bool input_idle(void *display) {
    return display && ptr(base, 0xb1a1f668) == (uintptr_t)display && f32((uintptr_t)display, 0xc) <= 0 &&
        !u8(base, 0x27dc8f9) && !u8(base, 0x257a70e) && !u8(base, 0x257a70f) && !u8(base, 0x257a710);
}

// 触屏下滑火把在走廊会同时触发前进。只在点击时借一次原版火把面板的输入处理，
// 进入后立即还原分发表，不安装逐帧查询。0xcbbee0 设置的是单次减光输入 +0xc4；
// 0xcbccf0 仍由引擎检查许可、执行并清除。绝不写亮度、整灭(+0xc5)或消耗火把(+0xc6)。
static uint32_t millis(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint32_t)((uint64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000);
}

static void on_light(void *overlay, const void *settings, const void *modifier, void *display) {
    uint64_t request = atomic_exchange_explicit(&dim_request, 0, memory_order_acq_rel);
    int armed = swap(base + LIGHT_SLOT, (uintptr_t)on_light, (uintptr_t)render_light);
    unsigned char *input = (unsigned char *)overlay + 0xc4;
    int send = armed && request && millis() - (uint32_t)request < 150 &&
        (request >> 32) == atomic_load_explicit(&serial, memory_order_acquire) &&
        *(uintptr_t *)overlay == base + LIGHT_VTABLE && input_idle(display) &&
        !input[0] && !input[1] && !input[2];
    if (send) input[0] = 1;
    render_light(overlay, settings, modifier, display);
    if (send) input[0] = 0; // 面板提前返回也不留到之后的输入周期。
}

static void cancel_dim(void) {
    atomic_store_explicit(&dim_request, 0, memory_order_release);
    swap(base + LIGHT_SLOT, (uintptr_t)on_light, (uintptr_t)render_light);
}

JNIEXPORT jboolean JNICALL JNI(dim)(JNIEnv *env, jobject self, jint version) {
    (void)env; (void)self;
    if (!base || (uint32_t)version != atomic_load_explicit(&serial, memory_order_acquire) ||
        __atomic_load_n((uintptr_t *)(base + FORMAT_SLOT), __ATOMIC_ACQUIRE) != (uintptr_t)on_format) return JNI_FALSE;
    uint_fast64_t empty = 0, request = ((uint64_t)(uint32_t)version << 32) | millis();
    if (!atomic_compare_exchange_strong(&dim_request, &empty, request)) return JNI_FALSE;
    if (swap(base + LIGHT_SLOT, (uintptr_t)render_light, (uintptr_t)on_light)) return JNI_TRUE;
    atomic_compare_exchange_strong(&dim_request, &request, 0);
    return JNI_FALSE;
}

// 0x8b19d8 → 0xe62044，原版按钮队列已处理完毕，尚未进入本次副本更新。
// 主线程只发布一条请求。游戏线程独占读取，先撤钩再调用原版，绝不挂起等待许可或重放。
static void on_update(void *display, float dt) {
    int ready = READY;
    bool claimed = atomic_compare_exchange_strong(&pending_state, &ready, CLAIMED);
    bool selected = false;
    uint32_t source = 0;
    if (claimed) {
        if (swap(base + UPDATE_SLOT, (uintptr_t)on_update, (uintptr_t)update_raid) &&
            millis() - pending.start < 150 && pending.version == atomic_load(&serial) && input_idle(display) &&
            __atomic_load_n((uintptr_t *)(base + PANEL_SLOT), __ATOMIC_ACQUIRE) == (uintptr_t)on_select) {
            source = pending.version;
            selected = dispatch_action(base, (uintptr_t)display, &pending.action) && !pending.action.area &&
                (pending.action.action == SKILL || pending.action.action == MOVE);
        }
        atomic_store(&pending_state, IDLE);
    }
    update_raid(display, dt);
    if (claimed) notify_event(selected, source); // 选队员、取消、被拒绝等情况可能没有状态迁移。
}

static bool offer(uint32_t version, const Request *action) {
    int idle = IDLE;
    if (!base || version != atomic_load(&serial) ||
        __atomic_load_n((uintptr_t *)(base + PANEL_SLOT), __ATOMIC_ACQUIRE) != (uintptr_t)on_select ||
        !atomic_compare_exchange_strong(&pending_state, &idle, FILLING)) return false;
    pending.action = *action;
    pending.version = version;
    pending.start = millis();
    // 发布前先确认占有原槽。游戏线程若正好经过 FILLING，只透传更新，不会取走半条请求。
    bool installed = swap(base + UPDATE_SLOT, (uintptr_t)update_raid, (uintptr_t)on_update);
    atomic_store(&pending_state, installed ? READY : IDLE);
    return installed;
}

JNIEXPORT jboolean JNICALL JNI(submit)(JNIEnv *env, jobject self, jint version, jint action,
        jint actor, jint selected, jint slot, jint target, jint rank, jint count, jint round, jint turn,
        jint phase, jint points, jint food, jint amount, jint key, jint mode, jintArray party,
        jlong area, jlong prop, jlong monster_class) {
    (void)self;
    if (!party || action < SKILL || action > REST) return JNI_FALSE;
    int n = (*env)->GetArrayLength(env, party);
    if (n < 1 || n > 4) return JNI_FALSE;
    Request q = {.action = action, .actor = actor, .selected = selected, .slot = slot,
        .target = target, .rank = rank, .count = count, .round = round, .turn = turn,
        .phase = phase, .points = points, .food = food, .amount = amount, .key = key, .mode = mode,
        .area = area, .prop = prop, .monster_class = monster_class, .party_size = n};
    (*env)->GetIntArrayRegion(env, party, 0, n, q.party);
    return !(*env)->ExceptionCheck(env) && offer((uint32_t)version, &q);
}

static void cancel_action(void) {
    int ready = READY;
    if (atomic_compare_exchange_strong(&pending_state, &ready, IDLE))
        swap(base + UPDATE_SLOT, (uintptr_t)on_update, (uintptr_t)update_raid);
}

JNIEXPORT void JNICALL JNI(clearPending)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    cancel_action();
    if (base) cancel_dim();
}

static const struct { uintptr_t slot, call, hook; } hooks[] = {
    { RAID_DELETE_SLOT, RAID_DELETE_CALL, (uintptr_t)on_raid_delete },
    { PANEL_SLOT, PANEL_CALL, (uintptr_t)on_select },
    { CAMP_INTRO_SLOT, CAMP_INTRO_CALL, (uintptr_t)on_camp_intro },
    { CAMP_MEAL_SLOT, CAMP_MEAL_CALL, (uintptr_t)on_camp_meal },
    { CAMP_RESUME_SLOT, CAMP_RESUME_CALL, (uintptr_t)on_camp_resume },
    { CAMP_OUTRO_SLOT, CAMP_OUTRO_CALL, (uintptr_t)on_camp_outro },
    { PROP_SLOT, PROP_CALL, (uintptr_t)on_active },
    { DOOR_SLOT, PROP_CALL, (uintptr_t)on_active },
    { TORCH_SLOT, TORCH_CALL, (uintptr_t)on_torch },
    { FORMAT_SLOT, 0, (uintptr_t)on_format }, // 唯一一个指向 NSO 外的导入槽
};
#define HOOK_COUNT (sizeof(hooks) / sizeof(hooks[0]))

static uintptr_t original(uintptr_t b, size_t i) {
    return hooks[i].call ? b + hooks[i].call : (uintptr_t)format;
}

static void rollback(uintptr_t b, size_t count) {
    while (count) {
        size_t i = --count;
        swap(b + hooks[i].slot, hooks[i].hook, original(b, i));
    }
}

static void restore_slots(uintptr_t b) { rollback(b, HOOK_COUNT); }

static int install_slots(uintptr_t b) {
    for (size_t i = 0; i < HOOK_COUNT; i++) {
        if (!swap(b + hooks[i].slot, original(b, i), hooks[i].hook)) {
            rollback(b, i);
            return 0;
        }
    }
    return 1;
}

JNIEXPORT jlong JNICALL JNI(install)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    uintptr_t b = locate();
    if (!b) return 0;
    uintptr_t target = __atomic_load_n((uintptr_t *)(b + FORMAT_SLOT), __ATOMIC_ACQUIRE);
    if (target < 0x10000000) {
        log_reject("import-slot-unready", target, 0);
        return 0;
    }
    Dl_info info;
    memset(&info, 0, sizeof(info));
    int has_sym = dladdr((void *)target, &info);
    if (base && b != base) {
        log_reject("base-changed", b, base);
        return -1;
    }
    if (!has_sym || !info.dli_sname || strcmp(info.dli_sname, "nx_vsnprintf") || (uintptr_t)info.dli_saddr != target) {
        log_reject("vsnprintf-import", target, has_sym && info.dli_saddr ? (uintptr_t)info.dli_saddr : 0);
        return -1;
    }
    static const struct { uintptr_t off, expect; } tables[] = {
        { PANEL_VTABLE + 0x18, 0xd00ea0 }, // 32 字节按钮回调复制器
        { UPDATE_SLOT, UPDATE_CALL },
        { LIGHT_SLOT, LIGHT_CALL },
        { LIGHT_VTABLE + 0x20, 0xcbbe30 },
        { 0x11488f0 + 8 * 8, 0xeda388 }, // as_raid_update
        { 0x1166ec0, 0xeb2b33 }, // bs_none
        { 0x1166ec0 + 29 * 8, 0xedb4b9 },
        { 0x1166ec0 + 30 * 8, 0xe9c505 },
    };
    for (size_t i = 0; i < sizeof(tables) / sizeof(tables[0]); i++) {
        uintptr_t got = __atomic_load_n((uintptr_t *)(b + tables[i].off), __ATOMIC_ACQUIRE);
        if (got != b + tables[i].expect) {
            log_reject("table-slot", tables[i].off, got);
            return -1;
        }
    }
    for (size_t i = 0; i < HOOK_COUNT; i++) {
        if (!hooks[i].call) continue;
        uintptr_t got = __atomic_load_n((uintptr_t *)(b + hooks[i].slot), __ATOMIC_ACQUIRE);
        if (got != b + hooks[i].call) {
            log_reject("hook-slot", hooks[i].slot, got);
            return -1;
        }
    }
    if (!base) {
        events = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
        if (events < 0) {
            log_reject("eventfd-failed", 0, 0);
            return -1;
        }
        if (pipe2(transfer, O_NONBLOCK | O_CLOEXEC) != 0) {
            log_reject("pipe-failed", 0, 0);
            close(events);
            events = -1;
            return -1;
        }
        base = b;
        format = (void *)target;
        select_skill = (void *)(b + PANEL_CALL);
        delete_raid_display = (void *)(b + RAID_DELETE_CALL);
        camp_intro = (void *)(b + CAMP_INTRO_CALL);
        camp_meal = (void *)(b + CAMP_MEAL_CALL);
        camp_resume = (void *)(b + CAMP_RESUME_CALL);
        camp_outro = (void *)(b + CAMP_OUTRO_CALL);
        render_light = (void *)(b + LIGHT_CALL);
        update_raid = (void *)(b + UPDATE_CALL);
        unproject = (void *)(b + UNPROJECT_CALL);
        torch_modified = (void *)(b + TORCH_CALL);
        set_active = (void *)(b + PROP_CALL);
    }
    if (target != (uintptr_t)format || !install_slots(b)) {
        log_reject("install-slots", target, (uintptr_t)format);
        return -1;
    }
    reject_log_ms = 0;
    return (jlong)b;
}

JNIEXPORT void JNICALL JNI(uninstall)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    if (base && locate() == base) {
        cancel_action();
        end_hover();
        cancel_dim();
        restore_slots(base);
    }
}

// Android 的非调试应用不能打开 /proc/self/mem。用线程私有的本地管道复制自身对象，
// 内核为 write 检查源地址：若游戏恰好释放了对象，返回 EFAULT 而不是产生 SIGSEGV。
// 每次 <= PIPE_BUF，写、读严格配对；没有远程进程、信号处理器或常驻读线程。
JNIEXPORT jbyteArray JNICALL JNI(copy)(JNIEnv *env, jobject self, jlong at, jint size) {
    (void)self;
    if (!base || at < 0x10000 || at >= (1LL << 48) || size <= 0 || size > 0x5000) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, size);
    if (!out) return NULL;
    jbyte tmp[4096];
    for (int pos = 0; pos < size;) {
        int n = size - pos < (int)sizeof(tmp) ? size - pos : (int)sizeof(tmp);
        ssize_t written = TEMP_FAILURE_RETRY(write(transfer[1], (const void *)(uintptr_t)(at + pos), n));
        if (written <= 0 || TEMP_FAILURE_RETRY(read(transfer[0], tmp, written)) != written || written != n) return NULL;
        (*env)->SetByteArrayRegion(env, out, pos, n, tmp);
        pos += n;
    }
    return out;
}

JNIEXPORT jint JNICALL JNI(descriptor)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return dup(events);
}

JNIEXPORT jint JNICALL JNI(version)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return (jint)atomic_load_explicit(&serial, memory_order_acquire);
}
