// 仅用于 :nx 内已校验的 ARM64 引擎。只替换可写的分发表项，绝不改指令或映射权限。
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <jni.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <sys/eventfd.h>
#include <time.h>
#include <unistd.h>

#define JNI(name) Java_moe_ddlauncher_battle_BattleEvents_##name
#define FORMAT_SLOT 0x119d068  // NSO 的 vsnprintf 导入，PLT 0xe65a20
#define STATE_FORMAT 0xef1bc8  // Battle: state change to %s, (from %s). %d
#define RAID_READY_FORMAT 0xebda77 // as_raid_start_done_loading - RaidStartDoneLoading() %f
#define RAID_DELETE_SLOT 0x1186ff0 // RaidDisplay 虚表 +8，离开副本时由 0x8dc5c4 调用
#define RAID_DELETE_CALL 0xd504f0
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
static atomic_uint_fast64_t dim_request;
static atomic_uint_fast64_t cancel_request, cancel_target;
static atomic_uint_fast64_t hover_position;
typedef struct { float x, y; } ScreenPoint;
typedef struct { float x, y, z; } WorldPoint;
static WorldPoint (*unproject)(void *, const ScreenPoint *);
static uint32_t millis(void);
static void (*render_light)(void *, const void *, const void *, void *);

static void notify(void) {
    int saved = errno;
    atomic_fetch_add_explicit(&serial, 1, memory_order_release);
    // 不在引擎线程调用 Java、分配对象或等待消费者。eventfd 自行合并突发通知。
    while (eventfd_write(events, 1) < 0 && errno == EINTR) {}
    errno = saved;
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

// 只处理由原版按钮实际派发的那一次点击。普通战斗重复点是重选；0xd0106c 的
// 同槽切换分支才是取消。核对版本、英雄和原生槽后，仅修改本次回调的栈上副本。
// 不改原按钮、技能指针、行动状态或输入冷却，原版未派发回调时不做任何事。
static int cancel_click(const unsigned char *click) {
    uint_fast64_t request = atomic_load_explicit(&cancel_request, memory_order_acquire);
    if (!request) return 0;
    uint64_t target = atomic_load_explicit(&cancel_target, memory_order_relaxed);
    if (!atomic_compare_exchange_strong(&cancel_request, &request, 0) ||
        millis() - (uint32_t)request >= 150 || (request >> 32) != atomic_load(&serial) ||
        *(const uintptr_t *)click != base + PANEL_VTABLE || click[0x18] != 1 ||
        *(const uint32_t *)(click + 0x14) != (uint32_t)target) return 0;
    // 与此回调在同一引擎线程，Raid 和当前英雄正是回调要使用的对象，不跨帧保留。
    const unsigned char *raid = *(const unsigned char **)(base + 0xb1a23990);
    if (!raid || *(const int *)(raid + 0x4ac0) != 30 || (raid[0x48fc] & 1) ||
        *(const int *)(raid + 0x5098) != 0) return 0;
    const unsigned char *hero = *(const unsigned char **)(raid + 0x3e8);
    return hero && hero == *(const unsigned char **)(raid + 0x4920) &&
        *(const uintptr_t *)hero == base + 0x11695c8 && *(const uintptr_t *)(hero + 0x8e0) &&
        *(const uint32_t *)(hero + 0x12f4) == (target >> 32) &&
        *(const uint32_t *)(hero + 0x13a0) == (uint32_t)target;
}

static void on_select(void *closure) {
    // 0xd00ea0 复制完整 0x20 字节；+0x14 为原生索引，+0x18 为重复点击保留选择。
    _Alignas(8) unsigned char toggle[0x20];
    if (cancel_click(closure)) {
        memcpy(toggle, closure, sizeof(toggle));
        toggle[0x18] = 0;
        closure = toggle;
    }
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
        if (!strcmp(perm, "r-xp") && end - start == 0xe67000 && !strchr(line, '/') &&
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
    if (!base || x < 40 || x > 1880 || y < 165 || y > 697 ||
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
        *(uintptr_t *)overlay == base + LIGHT_VTABLE && display &&
        *(uintptr_t *)(base + 0xb1a1f668) == (uintptr_t)display &&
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

JNIEXPORT jboolean JNICALL JNI(armCancel)(JNIEnv *env, jobject self, jint version, jint guid, jint slot) {
    (void)env; (void)self;
    if (!base || slot < 0 || slot > 7 || atomic_load(&cancel_request) ||
        (uint32_t)version != atomic_load_explicit(&serial, memory_order_acquire) ||
        __atomic_load_n((uintptr_t *)(base + PANEL_SLOT), __ATOMIC_ACQUIRE) != (uintptr_t)on_select) return JNI_FALSE;
    // 唯一生产者是主线程。消费者先读目标再用 CAS 认领，失焦或撤销后的旧请求不能复用。
    atomic_store(&cancel_target, ((uint64_t)(uint32_t)guid << 32) | (uint32_t)slot);
    atomic_store_explicit(&cancel_request, ((uint64_t)(uint32_t)version << 32) | millis(), memory_order_release);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI(clearPending)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    atomic_store(&cancel_request, 0);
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
    if (target < 0x10000000) return 0;
    Dl_info info;
    if ((base && b != base) || !dladdr((void *)target, &info) || !info.dli_sname ||
        strcmp(info.dli_sname, "nx_vsnprintf") || (uintptr_t)info.dli_saddr != target ||
        *(uintptr_t *)(b + PANEL_VTABLE + 0x18) != b + 0xd00ea0 || // 32 字节按钮回调复制器
        *(uintptr_t *)(b + LIGHT_SLOT) != b + LIGHT_CALL ||
        *(uintptr_t *)(b + LIGHT_VTABLE + 0x20) != b + 0xcbbe30 ||
        *(uintptr_t *)(b + 0x11488f0 + 8 * 8) != b + 0xeda388 || // as_raid_update
        *(uintptr_t *)(b + 0x1166ec0) != b + 0xeb2b33 || // bs_none
        *(uintptr_t *)(b + 0x1166ec0 + 29 * 8) != b + 0xedb4b9 ||
        *(uintptr_t *)(b + 0x1166ec0 + 30 * 8) != b + 0xe9c505) return -1;
    for (size_t i = 0; i < HOOK_COUNT; i++) {
        if (hooks[i].call && __atomic_load_n((uintptr_t *)(b + hooks[i].slot), __ATOMIC_ACQUIRE) != b + hooks[i].call) return -1;
    }
    if (!base) {
        events = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
        if (events < 0) return -1;
        if (pipe2(transfer, O_NONBLOCK | O_CLOEXEC) != 0) {
            close(events);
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
        unproject = (void *)(b + UNPROJECT_CALL);
        torch_modified = (void *)(b + TORCH_CALL);
        set_active = (void *)(b + PROP_CALL);
    }
    if (target != (uintptr_t)format || !install_slots(b)) return -1;
    return (jlong)b;
}

JNIEXPORT void JNICALL JNI(uninstall)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    atomic_store(&cancel_request, 0);
    if (base && locate() == base) {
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
