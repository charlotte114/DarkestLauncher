// 方案 A：从启动器直接跳入指定存档位（不经过标题页与存档选择页的前端展示/过场）。
//
// 原理（仅适配已严格核对的 2.2.1 引擎 exefs/main SHA-256 =
//   4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760）：
// - 引擎 App 状态机：请求状态 [B+0xb1a8cde4]，当前状态 [B+0xb1a8cde8]。
//   22 as_fe_flow_start 创建 FrontEndDisplay(FE) 存入全局 [B+0xb1a74e10]，随后 23 as_fe_flow_update。
//   前端页面（开屏视频、标题页 START、存档选择页 SAVES）全部只是 23 状态内的 States 子状态。
// - 真正读档的后端入口是 App 状态 24（as_fe_flow_finish，case 0x8ea40c）：
//   它读全局 FE、SaveSlot 数组 FE+0x1418、选中槽号 FE+0x1a94，把该 SaveSlot 的内嵌 Meta
//   （applied_ugcs mod 列表、dlc 列表、game_mode、estatename 等）拷入全局 Profile（0xb1a8bf48），
//   写入全局槽号与目录名 "profile_N"，挂载存储设备槽 5，销毁 FE 并链式 SetNextState(1 as_process_profile)，
//   随后由原版 1→2→（副本 6 / 小镇 19）完成加载。与手动点击存档按钮走的是同一个后端 case。
//
// 本文件只做两件事：
// 1) 在游戏主线程（FE 每帧 Update 虚槽 +0x60）观测：当 as 为 23、FE 有效、槽位描述已就绪且
//    States 刚完成 PREAMBLE 进入 6（语言/设置/战役枚举/槽元数据已由原版初始化完成）时，
//    立即写好 FE->selected_slot、清备份覆盖标志，写 App 请求状态 = 24（SetNextState(24)）。
//    不调用 Campaign 回调、不调用确认读档回调，因此不触发标题页淡出和存档页滑入/过场动画。
// 2) 跳入 24 后彻底不再访问 FE（FE 会被 24 销毁），由 Java 工作线程轮询静态 App 状态位：
//    在状态 25（读盘等待点屏）限频派发 nxTouch 跳过“点屏继续”，到达 8（副本更新）或 19（小镇更新）后
//    由 Java 调用 nativeUninstall 原子还原全部钩子。
//
// 空存档位没有可读的 persist.game.json：改用原版 Campaign 回调进 SAVES 再调原版信封点击，
// 直接打开官方新建存档（DLC/模式/命名）界面，不替玩家擅自决定难度与存档名。
//
// 安全原则：所有 hook 均为可写数据段槽位的原子 CAS 替换，不修改任何代码页权限；
// 不扫描堆内存；所有函数地址与 case 入口指令字做严格指纹校验，不符则拒绝安装并回退手动启动。
#define _GNU_SOURCE
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

#define LOG_TAG "DirectSave"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

// NSO RVA（仅对指纹样本有效）
#define OFF_FE_VTABLE_POINT     0x114b4a0ULL    // FrontEndFlow::Screen::FrontEndDisplay 主虚表地址点
#define OFF_FE_PROGRESS_VTABLE  (OFF_FE_VTABLE_POINT + 0xa8ULL)
#define OFF_FE_UPDATE_VT        (OFF_FE_VTABLE_POINT + 0x60ULL) // Update(float) 虚槽
#define OFF_FE_GLOBAL_PTR       0xb1a74e10ULL   // 全局 FrontEndDisplay* 指针槽
#define OFF_SLOTS_ARRAY         0x1418ULL       // FE->SaveSlot*（vector begin）
#define SAVE_SLOT_STRIDE        0xc10ULL
#define OFF_SLOT_HAS_SAVE       0x145ULL        // SaveSlot.hasSave (byte)
#define OFF_FE_CUR_STATE        0x1ba8ULL       // FrontEndFlow::States 当前态
#define OFF_FE_SEL_SLOT         0x1a94ULL       // FE->selected_slot（状态 24 从这里读槽号）
#define OFF_APP_NEXT_STATE      0xb1a8cde4ULL   // App SetNextState 请求状态
#define OFF_APP_CUR_STATE       0xb1a8cde8ULL   // App 当前状态
#define OFF_BACKUP_OVERRIDE     0x27dcfc9ULL    // 非 0 时加载器改读 backup 覆盖前缀，正常进档须为 0
#define OFF_SLOT_UGCS_VEC       0x350ULL        // SaveSlot.applied_ugcs vector<UGCId>（begin,end,cap）
#define OFF_SLOT_DLC_VEC        0x790ULL        // SaveSlot.dlc vector<UGCId>
#define OFF_SLOT_RAIDDUNGEON    0x9c8ULL        // SaveSlot.raiddungeon char[128]
#define OFF_SLOT_GAME_MODE      0xa48ULL        // SaveSlot.game_mode char[128]
#define OFF_SLOT_ESTATE_NAME    0xac8ULL        // SaveSlot.estatename char[128]
#define OFF_SLOT_META_OK        0xc0cULL        // SaveSlot.Meta 成功标志（拷到 G.game_json_ok；新档须为 0）
#define OFF_SLOT_INRAID         0xc0dULL        // SaveSlot.inraid（拷到 G.inraid）
#define FN_OP_NEW_PLT           0xe65a00ULL     // operator new(unsigned long) PLT
#define FN_OP_DELETE_SIZED_PLT  0xe659a0ULL     // operator delete(void*, size_t) PLT（vector 释放用）
#define OFF_EGL_SWAP_GOT        0x119d550ULL    // eglSwapBuffers 导入槽 GOT

// 被直接调用或取地址的原版函数 / 状态分支 RVA
#define FN_PROGRESS_FORWARD     0x94ea50ULL     // ProgressForwardInternal（虚槽 +0xa8）
#define FN_FE_UPDATE            0x949740ULL     // FrontEndDisplay::Update(float)
#define FN_CAMPAIGN_INVOKER     0x95e950ULL     // Campaign 按钮 invoker（闭包 +8 = FE）
#define FN_ENVELOPE_CLICK       0x95c0a0ULL     // 信封点击（x0 = FE, w1 = slot），空槽打开新建流程
#define OFF_CASE24_ENTRY        0x8ea40cULL     // UpdateStateInternal 状态 24 case 入口

// App 状态（as_*）
enum {
    AS_PROCESS_PROFILE = 1,
    AS_LOAD_CAMPAIGN = 2,
    AS_RAID_UPDATE = 8,
    AS_TOWN_VISIT_UPDATE = 19,
    AS_FE_FLOW_UPDATE = 23,
    AS_FE_FLOW_FINISH = 24,
    AS_LOADING_SCREEN_WAIT = 25,
};

enum { FE_STATE_START = 6, FE_STATE_SAVES = 8 };

enum { DRV_IDLE = 0, DRV_RUNNING = 1, DRV_SUCCESS = 2, DRV_FAILED = 3 };

enum { PHASE_PLAN_A = 0, PHASE_CREATE_SAVES = 1, PHASE_ENTERING = 2, PHASE_DONE = 3 };

enum {
    FAIL_NONE = 0,
    FAIL_TIMEOUT = 1,
    FAIL_EMPTY_SLOT = 2,
    FAIL_HEALTH = 3,
    FAIL_FE_LOST = 4,
};

static uintptr_t base_b;
static uintptr_t (*orig_swap)(void *, void *);
static void (*orig_fe_update)(void *, float);
static uintptr_t swap_got_addr;
static int swap_hook_installed, fe_hook_installed;
static atomic_flag tick_lock = ATOMIC_FLAG_INIT;

static atomic_int drv_state = DRV_IDLE;
static atomic_int fail_reason = FAIL_NONE;
static atomic_int target_slot = -1;
static atomic_bool tap_pending = false;

// 启动器新建存档预设（只在 nativeStart 里、写 drv_state=RUNNING 之前写一次，之后只读）
static int has_new_cfg = 0;
static char cfg_name[128];
static char cfg_mode[64];
static int cfg_dlc_n = 0;
static char cfg_dlcs[24][64];
static int cfg_mod_n = 0;
static char cfg_mods[512][128];

static int phase = PHASE_DONE;
static uintptr_t fe_addr;
static uint64_t driver_start_ms, last_fe_scan_ms, saves_since_ms;
static int last_as_pair = -1;
static int last_logged_cur = -1;

typedef struct { uintptr_t a, b; } Range;
static Range map_ranges[8192];
static size_t map_count;

static uint64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000ULL);
}

static void refresh_maps(void) {
    map_count = 0;
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return;
    char line[512], perm[8];
    unsigned long long s, e;
    while (fgets(line, sizeof(line), f) && map_count < 8192) {
        if (sscanf(line, "%llx-%llx %7s", &s, &e, perm) != 3) continue;
        if (perm[0] == 'r' && (perm[1] == 'w' || perm[2] == 'w')) {
            map_ranges[map_count].a = (uintptr_t)s;
            map_ranges[map_count].b = (uintptr_t)e;
            map_count++;
        }
    }
    fclose(f);
}

static bool ptr_readable(const void *p, size_t len) {
    uintptr_t addr = (uintptr_t)p;
#if defined(__aarch64__)
    // Android ARM64 的堆指针可能携带顶字节标签。只在与 /proc/self/maps 对比时去掉标签。
    addr &= UINT64_C(0x00ffffffffffffff);
#endif
    if (addr < 0x10000) return false;
    for (size_t i = 0; i < map_count; i++) {
        if (addr >= map_ranges[i].a && addr < map_ranges[i].b && len <= map_ranges[i].b - addr) return true;
    }
    return false;
}

static bool is_mapped_ptr(uint64_t p, size_t len) {
    return ptr_readable((const void *)(uintptr_t)p, len);
}

static uintptr_t locate_base(void) {
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return 0;
    char line[512], perm[8];
    uintptr_t candidate = 0;
    while (fgets(line, sizeof(line), f)) {
        unsigned long long s, e;
        if (sscanf(line, "%llx-%llx %7s", &s, &e, perm) != 3) continue;
        if (!perm[0] || perm[0] != 'r' || strchr(line, '/')) continue;
        size_t sz = (size_t)(e - s);
        if (sz == 0x110a000 || sz == 0xe67000) {
            if ((uintptr_t)s >= 0x10000 &&
                memcmp((const void *)(uintptr_t)s, "\x01\0\0\0\x5c\x70\xe6\0", 8) == 0) {
                candidate = (uintptr_t)s;
            }
        }
        if (candidate && s == candidate + 0x110a000 && strcmp(perm, "rw-p") == 0) {
            fclose(f);
            return candidate;
        }
        if (candidate && s > candidate + 0x110a000) candidate = 0;
    }
    fclose(f);
    return 0;
}

static bool fe_ptr_ok(uintptr_t fe) {
    if (!fe || (fe & 7)) return false;
    if (!ptr_readable((const void *)fe, OFF_SLOTS_ARRAY + 8)) return false;
    return *(volatile uintptr_t *)fe == base_b + OFF_FE_VTABLE_POINT;
}

static uintptr_t find_front_end(void) {
    // 只读 NSO 固定数据段全局指针槽 [B+0xb1a74e10]，绝不扫描堆页（防并发 munmap 竞态）。
    if (fe_ptr_ok(fe_addr)) return fe_addr;
    fe_addr = 0;
    refresh_maps();
    if (!ptr_readable((const void *)(base_b + OFF_FE_GLOBAL_PTR), 8)) return 0;
    uintptr_t g = *(volatile uintptr_t *)(base_b + OFF_FE_GLOBAL_PTR);
    if (g && fe_ptr_ok(g)) {
        fe_addr = g;
        return g;
    }
    return 0;
}

static bool slots_names_ready(uintptr_t slots) {
    if (!is_mapped_ptr(slots, SAVE_SLOT_STRIDE * 3)) return false;
    const char *s0 = (const char *)slots;
    const char *s1 = (const char *)(slots + SAVE_SLOT_STRIDE);
    const char *s2 = (const char *)(slots + SAVE_SLOT_STRIDE * 2);
    return memcmp(s0, "profile_0", 9) == 0 &&
           memcmp(s1, "profile_1", 9) == 0 &&
           memcmp(s2, "profile_2", 9) == 0;
}

static void call_campaign_click(uintptr_t fe) {
    struct { uint64_t pad; uintptr_t fe; } closure = { 0, fe };
    typedef void (*Fn)(void *);
    ((Fn)(base_b + FN_CAMPAIGN_INVOKER))(&closure);
}

static void copy_utf8_nul(char *dst, size_t cap, const char *src) {
    if (!dst || cap == 0) return;
    if (!src) { dst[0] = '\0'; return; }
    size_t n = strlen(src);
    if (n >= cap) {
        n = cap - 1;
        while (n > 0 && ((unsigned char)src[n] & 0xc0) == 0x80) n--;
    }
    memcpy(dst, src, n);
    dst[n] = '\0';
}

// 用引擎自己的 operator new / sized delete 替换 std::vector<UGCId> 内容（UGCId = {char name[0x80]; char source[0x40]}，共 0xc0 字节 POD）
static bool replace_ugc_vec(uintptr_t vec_addr, const char *const *items, int count, const char *source) {
    if (!vec_addr || !base_b || count < 0) return false;
    volatile uintptr_t *vec = (volatile uintptr_t *)vec_addr;
    uintptr_t old_begin = vec[0];
    uintptr_t old_cap = vec[2];
    if (count == 0) {
        vec[0] = 0;
        vec[1] = 0;
        vec[2] = 0;
    } else {
        size_t bytes = (size_t)count * 0xc0u;
        void *(*op_new)(size_t) = (void *(*)(size_t))(base_b + FN_OP_NEW_PLT);
        unsigned char *buf = (unsigned char *)op_new(bytes);
        if (!buf) return false;
        memset(buf, 0, bytes);
        for (int i = 0; i < count; i++) {
            unsigned char *el = buf + (size_t)i * 0xc0u;
            copy_utf8_nul((char *)el, 0x80, items[i]);
            copy_utf8_nul((char *)(el + 0x80), 0x40, source);
        }
        vec[0] = (uintptr_t)buf;
        vec[1] = (uintptr_t)(buf + bytes);
        vec[2] = (uintptr_t)(buf + bytes);
    }
    if (old_begin) {
        void (*op_del)(void *, size_t) = (void (*)(void *, size_t))(base_b + FN_OP_DELETE_SIZED_PLT);
        size_t old_bytes = (old_cap >= old_begin) ? (size_t)(old_cap - old_begin) : 0;
        op_del((void *)old_begin, old_bytes);
    }
    return true;
}

static void fail_driver(int reason, const char *msg) {
    fail_reason = reason;
    phase = PHASE_DONE;
    atomic_store(&tap_pending, false);
    atomic_store(&drv_state, DRV_FAILED);
    LOGW("driver stopped (reason=%d): %s", reason, msg);
}

static void direct_tick_inner(void) {
    if (atomic_load(&drv_state) != DRV_RUNNING) return;

    uint64_t now = now_ms();
    if (now - driver_start_ms > 90000ULL) {
        fail_driver(FAIL_TIMEOUT, "90s timeout");
        return;
    }

    uint32_t as_req = *(volatile uint32_t *)(base_b + OFF_APP_NEXT_STATE);
    uint32_t as_cur = *(volatile uint32_t *)(base_b + OFF_APP_CUR_STATE);

    if (phase == PHASE_ENTERING) {
        // 进入 24 之后严禁再访问 FE（FE 由 case 24 销毁），只读常驻的 App 状态全局变量
        int pair = (int)(as_req | (as_cur << 16));
        if (pair != last_as_pair) {
            LOGI("entering: app state req=%u cur=%u (t=%.2fs)", as_req, as_cur, (now - driver_start_ms) / 1000.0);
            last_as_pair = pair;
        }
        if ((as_cur == AS_RAID_UPDATE || as_cur == AS_TOWN_VISIT_UPDATE) && as_req == as_cur) {
            atomic_store(&tap_pending, false);
            atomic_store(&drv_state, DRV_SUCCESS);
            phase = PHASE_DONE;
            LOGI("PLAN A DIRECT ENTER SUCCESS slot=%d as=%u (%.2fs)", atomic_load(&target_slot), as_cur, (now - driver_start_ms) / 1000.0);
        }
        return;
    }

    // 以下两个阶段访问 FE，必须确认当前处于前端状态 23 且无待切换请求
    if (as_cur != AS_FE_FLOW_UPDATE || as_req != AS_FE_FLOW_UPDATE) return;

    if (!fe_ptr_ok(fe_addr)) {
        if (now - last_fe_scan_ms < 150) return;
        last_fe_scan_ms = now;
        fe_addr = find_front_end();
        if (!fe_addr) return;
        LOGI("FrontEndDisplay found @ %p", (void *)fe_addr);
    }

    uintptr_t fe = fe_addr;
    if (!fe_ptr_ok(fe)) { fe_addr = 0; return; }
    uint32_t cur = *(volatile uint32_t *)(fe + OFF_FE_CUR_STATE);

    if (phase == PHASE_PLAN_A) {
        if ((int)cur != last_logged_cur) {
            LOGI("FE States=%u (t=%.2fs), waiting for PREAMBLE->START ready", cur, (now - driver_start_ms) / 1000.0);
            last_logged_cur = (int)cur;
        }
        if (cur != FE_STATE_START) return;

        uintptr_t slots = *(volatile uintptr_t *)(fe + OFF_SLOTS_ARRAY);
        if (!slots_names_ready(slots)) return; // 原版 SetEnvelopesStates 尚未填槽名，下一帧再试

        int slot = atomic_load(&target_slot);
        uintptr_t sp = slots + (uintptr_t)slot * SAVE_SLOT_STRIDE;
        if (memcmp((const void *)sp, "profile_", 8) != 0) {
            fail_driver(FAIL_FE_LOST, "slot descriptor name mismatch");
            return;
        }
        uint8_t has_save = *(volatile uint8_t *)(sp + OFF_SLOT_HAS_SAVE);
        LOGI("PREAMBLE done (cur=6) at %.2fs: slot=%d hasSave=%u", (now - driver_start_ms) / 1000.0, slot, has_save);

        if (has_save == 1) {
            // 方案 A 直达：直接驱动 App 状态 24（原版 as_fe_flow_finish），不经过标题/存档页展示
            *(volatile uint32_t *)(fe + OFF_FE_SEL_SLOT) = (uint32_t)slot;
            *(volatile uint8_t *)(base_b + OFF_BACKUP_OVERRIDE) = 0;

            phase = PHASE_ENTERING;
            last_as_pair = -1;
            fe_addr = 0;
            LOGI("Plan A jump: SetNextState(24) for slot %d (no title / no save-select pages)", slot);
            *(volatile uint32_t *)(base_b + OFF_APP_NEXT_STATE) = AS_FE_FLOW_FINISH;
        } else if (has_new_cfg) {
            // 启动器新建档：DLC/难度/名字/MOD 已在启动器选好，直接填进 SaveSlot 后走官方后端 24→1→2 建档。
            // state 1 会复制 starting_save 模板并保留我们预填的 game_mode/estatename 与向量列表，随后写进 persist.game.json。
            LOGI("empty slot %d: direct new-save config name='%s' mode='%s' dlc=%d mods=%d", slot, cfg_name, cfg_mode, cfg_dlc_n, cfg_mod_n);
            const char *mod_ptrs[512];
            for (int i = 0; i < cfg_mod_n; i++) mod_ptrs[i] = cfg_mods[i];
            const char *dlc_ptrs[24];
            for (int i = 0; i < cfg_dlc_n; i++) dlc_ptrs[i] = cfg_dlcs[i];
            if (!replace_ugc_vec(sp + OFF_SLOT_UGCS_VEC, mod_ptrs, cfg_mod_n, "mod_local_source") ||
                !replace_ugc_vec(sp + OFF_SLOT_DLC_VEC, dlc_ptrs, cfg_dlc_n, "dlc")) {
                fail_driver(FAIL_FE_LOST, "replace UGC vector failed");
                return;
            }
            copy_utf8_nul((char *)(sp + OFF_SLOT_ESTATE_NAME), 0x80, cfg_name);
            copy_utf8_nul((char *)(sp + OFF_SLOT_GAME_MODE), 0x80, cfg_mode);
            copy_utf8_nul((char *)(sp + OFF_SLOT_RAIDDUNGEON), 0x80, "none");
            *(volatile uint8_t *)(sp + OFF_SLOT_INRAID) = 0;
            *(volatile uint8_t *)(sp + OFF_SLOT_META_OK) = 0;
            *(volatile uint32_t *)(fe + OFF_FE_SEL_SLOT) = (uint32_t)slot;
            *(volatile uint8_t *)(base_b + OFF_BACKUP_OVERRIDE) = 0;

            phase = PHASE_ENTERING;
            last_as_pair = -1;
            fe_addr = 0;
            LOGI("New save direct jump: SetNextState(24) for slot %d (no Activate DLC dialog / no title page)", slot);
            *(volatile uint32_t *)(base_b + OFF_APP_NEXT_STATE) = AS_FE_FLOW_FINISH;
        } else {
            // 未带新建配置（如外部调试直拉空槽）：退回原版官方新建对话框流程
            LOGI("empty slot %d: fallback to official new-save dialog flow", slot);
            saves_since_ms = now;
            call_campaign_click(fe);
            phase = PHASE_CREATE_SAVES;
        }
        return;
    }

    if (phase == PHASE_CREATE_SAVES) {
        if (cur != FE_STATE_SAVES) return;
        if (now - saves_since_ms < 800) return;
        int slot = atomic_load(&target_slot);
        LOGI("SAVES reached for empty slot %d: invoking official envelope click", slot);
        typedef void (*EnvFn)(uintptr_t, uint32_t);
        ((EnvFn)(base_b + FN_ENVELOPE_CLICK))(fe, (uint32_t)slot);
        fail_reason = FAIL_EMPTY_SLOT;
        phase = PHASE_DONE;
        atomic_store(&drv_state, DRV_FAILED);
    }
}

static void direct_tick(void) {
    if (atomic_flag_test_and_set_explicit(&tick_lock, memory_order_acquire)) return;
    direct_tick_inner();
    atomic_flag_clear_explicit(&tick_lock, memory_order_release);
}

static void my_fe_update(void *self, float dt) {
    void (*orig)(void *, float) = orig_fe_update;
    if (orig) orig(self, dt);
    else if (base_b) ((void (*)(void *, float))(base_b + FN_FE_UPDATE))(self, dt);
    // 只有处于 FE 驱动的阶段才进 direct_tick（PHASE_ENTERING 后不再触碰 FE）
    if (atomic_load(&drv_state) == DRV_RUNNING) {
        int ph = phase;
        if ((ph == PHASE_PLAN_A || ph == PHASE_CREATE_SAVES) && base_b &&
            *(volatile uint32_t *)(base_b + OFF_APP_CUR_STATE) == AS_FE_FLOW_UPDATE) {
            direct_tick();
        }
    }
}

static uintptr_t my_swap(void *dpy, void *surf) {
    uintptr_t (*orig)(void *, void *) = orig_swap;
    uintptr_t r = orig ? orig(dpy, surf) : 0;
    // PHASE_ENTERING 的完成检测同时挂在 swap 与 Java 轮询上，互相兜底
    if (atomic_load(&drv_state) == DRV_RUNNING) direct_tick();
    return r;
}

static int install_hook(void) {
    if (swap_hook_installed && fe_hook_installed) return 0;

    uintptr_t b = locate_base();
    if (!b) return -1;

    uintptr_t vt_slot = *(uintptr_t *)(b + OFF_FE_PROGRESS_VTABLE);
    uintptr_t as8_str_ptr = *(uintptr_t *)(b + 0x11488f0 + 8 * 8);
    if (vt_slot != b + FN_PROGRESS_FORWARD) {
        LOGW("fingerprint fail: FE vtable+0xa8 mismatch");
        return -2;
    }
    if (!as8_str_ptr || strcmp((const char *)as8_str_ptr, "as_raid_update") != 0) {
        LOGW("fingerprint fail: as_ table slot 8 mismatch");
        return -2;
    }
    const struct { uintptr_t off; uint32_t insn; } fns[] = {
        { FN_PROGRESS_FORWARD, 0xa9bb7bfdu },
        { FN_FE_UPDATE, 0xd103c3ffu },
        { FN_CAMPAIGN_INVOKER, 0xa9be7bfdu },
        { FN_ENVELOPE_CLICK, 0xd101c3ffu },
        { OFF_CASE24_ENTRY, 0xd0588c54u },
        { FN_OP_NEW_PLT, 0x900019d0u },
        { FN_OP_DELETE_SIZED_PLT, 0x900019d0u },
    };
    for (size_t i = 0; i < sizeof(fns) / sizeof(fns[0]); i++) {
        uint32_t got = *(volatile uint32_t *)(b + fns[i].off);
        if (got != fns[i].insn) {
            LOGW("fingerprint fail: off %p insn %08x != %08x", (void *)(b + fns[i].off), got, fns[i].insn);
            return -2;
        }
    }

    uintptr_t slot_addr = b + OFF_EGL_SWAP_GOT;
    uintptr_t cur = __atomic_load_n((uintptr_t *)slot_addr, __ATOMIC_ACQUIRE);
    if (!cur) return -3;
    Dl_info info;
    memset(&info, 0, sizeof(info));
    if (!dladdr((const void *)cur, &info) || (!info.dli_fname && !info.dli_fbase)) {
        LOGW("eglSwapBuffers GOT target %p has no dladdr", (void *)cur);
        return -3;
    }
    // 若 libddnx 文件名可见则校验一下（不同命名空间 dli_fname 可能为空字符串）
    if (info.dli_fname && info.dli_fname[0] && !strstr(info.dli_fname, "ddnx")) {
        LOGW("eglSwapBuffers GOT target unexpected module %s", info.dli_fname);
        return -3;
    }

    // FE Update 虚槽须在可写数据段且指向原版函数
    uintptr_t fe_slot_addr = b + OFF_FE_UPDATE_VT;
    uintptr_t cur_fe = __atomic_load_n((uintptr_t *)fe_slot_addr, __ATOMIC_ACQUIRE);
    if (cur_fe != b + FN_FE_UPDATE) {
        LOGW("FE Update vtable slot value %p != expected %p", (void *)cur_fe, (void *)(b + FN_FE_UPDATE));
        return -2;
    }

    base_b = b;
    orig_swap = (uintptr_t (*)(void *, void *))cur;
    swap_got_addr = slot_addr;
    orig_fe_update = (void (*)(void *, float))cur_fe;

    if (!__atomic_compare_exchange_n((uintptr_t *)slot_addr, &cur, (uintptr_t)my_swap, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
        LOGW("CAS swap GOT failed");
        return -3;
    }
    swap_hook_installed = 1;

    // 向量替换路径额外校验空槽后端入口 case 1 与分配器 GOT 槽非空
    if (*(volatile uint32_t *)(b + 0x8e9844ULL) != 0xd0588d14u ||
        !__atomic_load_n((uintptr_t *)(b + 0x119d058ULL), __ATOMIC_ACQUIRE) ||
        !__atomic_load_n((uintptr_t *)(b + 0x119d028ULL), __ATOMIC_ACQUIRE)) {
        LOGW("new-save vector helper fingerprint/GOT mismatch");
        return -2;
    }

    if (!__atomic_compare_exchange_n((uintptr_t *)fe_slot_addr, &cur_fe, (uintptr_t)my_fe_update, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
        LOGW("CAS FE Update slot failed, rolling back GOT");
        uintptr_t exp_my = (uintptr_t)my_swap;
        __atomic_compare_exchange_n((uintptr_t *)slot_addr, &exp_my, (uintptr_t)orig_swap, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
        swap_hook_installed = 0;
        return -3;
    }
    fe_hook_installed = 1;
    LOGI("DirectSave Plan A hooks installed: B=%p", (void *)base_b);
    return 0;
}

static void uninstall_hook(void) {
    // 只 CAS 还原数据槽位指针；保留 orig 函数指针不置 NULL，保证并发已入栈的 hook 仍能调原函数
    if (fe_hook_installed && base_b) {
        uintptr_t slot_addr = base_b + OFF_FE_UPDATE_VT;
        uintptr_t expected = (uintptr_t)my_fe_update;
        uintptr_t orig_fn = (uintptr_t)(base_b + FN_FE_UPDATE);
        __atomic_compare_exchange_n((uintptr_t *)slot_addr, &expected, orig_fn, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
    }
    if (swap_hook_installed && swap_got_addr && orig_swap) {
        uintptr_t expected = (uintptr_t)my_swap;
        __atomic_compare_exchange_n((uintptr_t *)swap_got_addr, &expected, (uintptr_t)orig_swap, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
    }
    fe_hook_installed = 0;
    swap_hook_installed = 0;
}

#define JNI(name) Java_moe_ddlauncher_DirectSave_##name

JNIEXPORT jint JNICALL JNI(nativeInstall)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return install_hook();
}

JNIEXPORT jint JNICALL JNI(nativeUninstall)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    atomic_store(&drv_state, DRV_IDLE);
    atomic_store(&target_slot, -1);
    atomic_store(&tap_pending, false);
    phase = PHASE_DONE;
    fe_addr = 0;
    uninstall_hook();
    return 0;
}

static void clear_new_cfg(void) {
    has_new_cfg = 0;
    cfg_dlc_n = 0;
    cfg_mod_n = 0;
    cfg_name[0] = '\0';
    cfg_mode[0] = '\0';
}

JNIEXPORT jboolean JNICALL JNI(nativeStart)(JNIEnv *env, jobject self, jint slot, jstring jname, jstring jmode, jobjectArray jdlcs, jobjectArray jmods) {
    (void)self;
    if (slot < 0 || slot >= 16) return JNI_FALSE;
    clear_new_cfg();
    if (jname && env) {
        const char *s = (*env)->GetStringUTFChars(env, jname, NULL);
        if (s) {
            copy_utf8_nul(cfg_name, sizeof(cfg_name), s);
            (*env)->ReleaseStringUTFChars(env, jname, s);
        }
        if (cfg_name[0]) {
            has_new_cfg = 1;
            if (jmode) {
                const char *m = (*env)->GetStringUTFChars(env, jmode, NULL);
                if (m) { copy_utf8_nul(cfg_mode, sizeof(cfg_mode), m); (*env)->ReleaseStringUTFChars(env, jmode, m); }
            }
            if (!cfg_mode[0]) strcpy(cfg_mode, "base");
            if (jdlcs) {
                jsize n = (*env)->GetArrayLength(env, jdlcs);
                if (n > 24) n = 24;
                for (int i = 0; i < n; i++) {
                    jstring js = (jstring)(*env)->GetObjectArrayElement(env, jdlcs, i);
                    if (js) {
                        const char *cs = (*env)->GetStringUTFChars(env, js, NULL);
                        if (cs) { copy_utf8_nul(cfg_dlcs[cfg_dlc_n], sizeof(cfg_dlcs[0]), cs); (*env)->ReleaseStringUTFChars(env, js, cs); }
                        (*env)->DeleteLocalRef(env, js);
                        if (cfg_dlcs[cfg_dlc_n][0]) cfg_dlc_n++;
                    }
                }
            }
            if (jmods) {
                jsize n = (*env)->GetArrayLength(env, jmods);
                if (n > 512) n = 512;
                for (int i = 0; i < n; i++) {
                    jstring js = (jstring)(*env)->GetObjectArrayElement(env, jmods, i);
                    if (js) {
                        const char *cs = (*env)->GetStringUTFChars(env, js, NULL);
                        if (cs) { copy_utf8_nul(cfg_mods[cfg_mod_n], sizeof(cfg_mods[0]), cs); (*env)->ReleaseStringUTFChars(env, js, cs); }
                        (*env)->DeleteLocalRef(env, js);
                        if (cfg_mods[cfg_mod_n][0]) cfg_mod_n++;
                    }
                }
            }
        }
    }
    if (!base_b || !swap_hook_installed) {
        if (install_hook() != 0) return JNI_FALSE;
    }
    atomic_store(&target_slot, slot);
    atomic_store(&fail_reason, FAIL_NONE);
    atomic_store(&tap_pending, false);
    fe_addr = 0;
    phase = PHASE_PLAN_A;
    driver_start_ms = now_ms();
    last_fe_scan_ms = 0;
    saves_since_ms = 0;
    last_as_pair = -1;
    last_logged_cur = -1;
    atomic_store(&drv_state, DRV_RUNNING);
    LOGI("nativeStart Plan A slot=%d", slot);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI(nativeCancel)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    clear_new_cfg();
    atomic_store(&drv_state, DRV_IDLE);
    atomic_store(&target_slot, -1);
    atomic_store(&tap_pending, false);
    phase = PHASE_DONE;
}

JNIEXPORT jint JNICALL JNI(nativeDriverState)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return atomic_load(&drv_state);
}

JNIEXPORT jint JNICALL JNI(nativeFailReason)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return fail_reason;
}

JNIEXPORT jboolean JNICALL JNI(nativePollLoadingTap)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    return atomic_exchange(&tap_pending, false) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI(nativeInLoadingWait)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    if (!base_b) return JNI_FALSE;
    uint32_t req = *(volatile uint32_t *)(base_b + OFF_APP_NEXT_STATE);
    uint32_t cur = *(volatile uint32_t *)(base_b + OFF_APP_CUR_STATE);
    return (req == AS_LOADING_SCREEN_WAIT && cur == AS_LOADING_SCREEN_WAIT) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI(nativeReachedTarget)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    if (!base_b) return JNI_FALSE;
    uint32_t req = *(volatile uint32_t *)(base_b + OFF_APP_NEXT_STATE);
    uint32_t cur = *(volatile uint32_t *)(base_b + OFF_APP_CUR_STATE);
    return (req == cur && (cur == AS_RAID_UPDATE || cur == AS_TOWN_VISIT_UPDATE)) ? JNI_TRUE : JNI_FALSE;
}

// ---------------------------------------------------------------------------
// ExitToLauncher（moe.ddlauncher.ExitToLauncher）：只读观察 App 状态机，不安装任何钩子、不改游戏内存。
//
// 游戏内「Save and Exit」官方链路（已在小镇与副本动态实测）：
//   UI::Panel::Menu::ShowBase 回调 action 7 -> FlushSaveData(5, ToMainMenu::$_0, 1)（先异步提交存档）
//     -> 完成回调 0x92d4e0 写 req = 3 (as_unload_campaign)
//     -> UpdateStateInternal case 3 (0x8e9bd0) 卸载战役并链式写 req = 22 (as_fe_flow_start)
//     -> COMMIT (0x8efdac..0x8efdf0) 写 cur = 3、req = 22
//     -> 下一拍 case 22 (0x8ea5f8) 才创建 FrontEndDisplay 并进 23（标题/菜单页）。
// 因此在 cur == 3 且 req == 22 时退出（以及 sawUnload 后进入 22/23 的兜底），
// 存档已经提交、卸载已完成、FE 菜单还没创建，玩家只看到原版红色庄园存档转场，然后直接回启动器。
// 冷启动走 21 -> 22 -> 23，不会进入 cur == 3，所以绝不误判冷启动。

#define JNI_EXIT(name) Java_moe_ddlauncher_ExitToLauncher_##name

#define OFF_APP_QUIT_REQ        0xb1a8ce8dULL   // App 退出请求字节（暂停菜单退出到桌面分支置 1）
#define OFF_AS_NAME_TABLE       0x11488f0ULL    // as_* 状态名字符串指针表
#define OFF_CASE3_ENTRY         0x8e9bd0ULL     // as_unload_campaign case 入口
#define OFF_CASE22_ENTRY        0x8ea5f8ULL     // as_fe_flow_start case 入口
#define OFF_COMMIT_CUR_STATE    0x8efdacULL     // str w8, [x20, #4]（cur = req 提交指令）

static uintptr_t exit_watch_base = 0;

JNIEXPORT jint JNICALL JNI_EXIT(nativePrepare)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    if (exit_watch_base) return 1;
    uintptr_t b = locate_base();
    if (!b) return 0; // NSO 尚未映射好，Java 稍后重试

    const struct { uintptr_t off; uint32_t insn; } fns[] = {
        { OFF_CASE3_ENTRY, 0xf0002da0u },
        { OFF_CASE22_ENTRY, 0x9400564eu },
        { OFF_COMMIT_CUR_STATE, 0xb9000688u },
    };
    for (size_t i = 0; i < sizeof(fns) / sizeof(fns[0]); i++) {
        uint32_t got = *(volatile uint32_t *)(b + fns[i].off);
        if (got != fns[i].insn) {
            LOGW("ExitToLauncher fingerprint fail: off %p insn %08x != %08x", (void *)(b + fns[i].off), got, fns[i].insn);
            return -1;
        }
    }
    const struct { int idx; const char *name; } names[] = {
        { 3, "as_unload_campaign" },
        { 22, "as_fe_flow_start" },
        { 23, "as_fe_flow_update" },
    };
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        uintptr_t p = *(volatile uintptr_t *)(b + OFF_AS_NAME_TABLE + (uintptr_t)names[i].idx * 8ULL);
        // 指针必须落在 NSO 只读段内，防异常构建下野指针解引用
        if (p < b + 0xe67000ULL || p >= b + 0x110a000ULL || strcmp((const char *)p, names[i].name) != 0) {
            LOGW("ExitToLauncher fingerprint fail: as_[%d] %p", names[i].idx, (void *)p);
            return -1;
        }
    }
    exit_watch_base = b;
    LOGI("ExitToLauncher read-only watcher ready B=%p", (void *)b);
    return 1;
}

JNIEXPORT jlong JNICALL JNI_EXIT(nativeReadPacked)(JNIEnv *env, jobject self) {
    (void)env; (void)self;
    uintptr_t b = exit_watch_base;
    if (!b) return -1LL;
    uint32_t r1 = *(volatile uint32_t *)(b + OFF_APP_NEXT_STATE);
    uint32_t cur = *(volatile uint32_t *)(b + OFF_APP_CUR_STATE);
    uint32_t r2 = *(volatile uint32_t *)(b + OFF_APP_NEXT_STATE);
    uint32_t req = (r1 == r2) ? r1 : r2;
    uint32_t quit = *(volatile uint8_t *)(b + OFF_APP_QUIT_REQ) ? 1u : 0u;
    uint64_t packed = (uint64_t)(req & 0xffffu) |
                     ((uint64_t)(cur & 0xffffu) << 16) |
                     ((uint64_t)quit << 32);
    return (jlong)packed;
}
