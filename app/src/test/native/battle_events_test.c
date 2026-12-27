// Linux 离线验证：使用内存中的假回调，不加载游戏或安装 Hook。
// cc -std=c11 -Wall -Wextra -Werror -O2 -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" app/src/test/native/battle_events_test.c -ldl -pthread -o /tmp/battle_events_test
#include "../../main/jni/battle_events.c"
#include <assert.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdlib.h>
#include <sys/mman.h>

static const char transition[] = "Battle: state change to %s, (from %s). %d";
static int original_format(char *dst, size_t size, const char *fmt, void *args) {
    return vsnprintf(dst, size, fmt, *(va_list *)args);
}

static void original_select(void *closure) { ++*(int *)closure; }

static void log_event(size_t size, const char *fmt, ...) {
    char text[128];
    va_list args;
    va_start(args, fmt);
    on_format(text, size, fmt, &args);
    va_end(args);
}

static void test_slots(void) {
    uintptr_t b = (uintptr_t)calloc(1, FORMAT_SLOT + sizeof(uintptr_t));
    assert(b);
    for (size_t i = 0; i < HOOK_COUNT; ++i) *(uintptr_t *)(b + hooks[i].slot) = original(b, i);
    for (size_t fail = 0; fail < HOOK_COUNT; ++fail) {
        uintptr_t *foreign = (uintptr_t *)(b + hooks[fail].slot);
        *foreign = 42;
        assert(!install_slots(b));
        for (size_t i = 0; i < HOOK_COUNT; ++i)
            assert(*(uintptr_t *)(b + hooks[i].slot) == (i == fail ? 42 : original(b, i)));
        *foreign = original(b, fail);
    }
    assert(install_slots(b));
    for (size_t i = 0; i < HOOK_COUNT; ++i) assert(*(uintptr_t *)(b + hooks[i].slot) == hooks[i].hook);
    restore_slots(b);
    for (size_t i = 0; i < HOOK_COUNT; ++i) assert(*(uintptr_t *)(b + hooks[i].slot) == original(b, i));
    free((void *)b);
}

static void original_active(void *prop, int active) {
    unsigned char *bytes = prop;
    if (bytes[0x10]) bytes[0x121] = active & 1;
}

static int original_torch(void *closure, void *event) {
    ++*(int *)closure;
    return *(int *)event;
}

static int renders, dim_inputs;
static void original_light(void *overlay, const void *settings, const void *modifier, void *display) {
    assert(display && settings == display && modifier == NULL);
    // 在原版面板处理前就要还原，模拟原版因当前条件不符提前返回，并不清除输入。
    assert(*(uintptr_t *)(base + LIGHT_SLOT) == (uintptr_t)original_light);
    ++renders;
    dim_inputs += ((unsigned char *)overlay)[0xc4];
}

static void test_dim(void) {
    // 只分配实际访问的几页；虚拟地址跨度与引擎一致。
    const size_t size = 0xb1a20000;
    void *image = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    assert(image != MAP_FAILED);
    base = (uintptr_t)image;
    uintptr_t overlay[32] = {base + LIGHT_VTABLE};
    unsigned char *flags = (unsigned char *)overlay + 0xc4;
    *(uintptr_t *)(base + 0xb1a1f668) = (uintptr_t)overlay;
    uintptr_t *slot = (uintptr_t *)(base + LIGHT_SLOT);
    render_light = original_light;
    *slot = (uintptr_t)render_light;
    jint version = JNI(version)(NULL, NULL);
    assert(!JNI(dim)(NULL, NULL, version)); // 未订阅
    *(uintptr_t *)(base + FORMAT_SLOT) = (uintptr_t)on_format;
    assert(!JNI(dim)(NULL, NULL, version - 1));
    assert(JNI(dim)(NULL, NULL, version));
    assert(!JNI(dim)(NULL, NULL, version));
    assert(*slot == (uintptr_t)on_light);
    on_light(overlay, overlay, NULL, overlay);
    assert(renders == 1 && dim_inputs == 1 && !flags[0] && !flags[1] && !flags[2]);
    // 模拟取消时引擎线程已取得回调地址、超时、原版已有其它火把操作、对象/版本已变化。
    for (int i = 0; i < 7; ++i) {
        assert(JNI(dim)(NULL, NULL, version));
        if (i == 0) JNI(clearPending)(NULL, NULL);
        if (i == 1) atomic_store(&dim_request, (uint64_t)(uint32_t)version << 32 | (millis() - 200u));
        flags[1] = i == 2;
        flags[2] = i == 3;
        *(uint8_t *)(base + 0x257a710) = i == 5; // 原版释放和侧栏减光恰好同帧
        if (i == 6) atomic_fetch_add(&serial, 1);
        void *display = i == 4 ? image : overlay;
        on_light(overlay, display, NULL, display);
        assert(!flags[0] && flags[1] == (i == 2) && flags[2] == (i == 3));
        assert(!atomic_load(&dim_request) && dim_inputs == 1);
    }
    assert(renders == 8);
    *slot = 42; // 不能替换或还原第三方的回调。
    assert(!JNI(dim)(NULL, NULL, version + 1));
    JNI(clearPending)(NULL, NULL);
    assert(*slot == 42 && !atomic_load(&dim_request));
    assert(!munmap(image, size));
    base = 0;
}

static WorldPoint original_projection(void *view, const ScreenPoint *point) {
    assert(view == &base);
    return (WorldPoint){ point->x, point->y, 1.5f };
}

static void test_hover(void) {
    // 无需任何游戏对象即可预览。传原坐标的调用、失效预览和撤销均不能产生触摸或状态通知。
    base = (uintptr_t)calloc(1, FORMAT_SLOT + sizeof(uintptr_t));
    assert(base);
    uintptr_t *slot = (uintptr_t *)(base + UNPROJECT_SLOT);
    uintptr_t site = base + MONSTER_HOVER_RETURN;
    unproject = original_projection;
    *slot = (uintptr_t)unproject;
    const ScreenPoint real = {555.f, 790.f};
    jint v = JNI(version)(NULL, NULL);
    assert(!JNI(hover)(NULL, NULL, v, 1400, 530));
    *(uintptr_t *)(base + PANEL_SLOT) = (uintptr_t)on_select;
    *(uint32_t *)(site - 4) = 0xd63f0100;
    assert(!JNI(hover)(NULL, NULL, v, 1400, 530));
    *(uint32_t *)site = 0xf9482ee0;
    assert(!JNI(hover)(NULL, NULL, v - 1, 1400, 530));
    assert(!JNI(hover)(NULL, NULL, v, 39, 530));
    assert(!JNI(hover)(NULL, NULL, v, 1400, 790));
    assert(!JNI(hover)(NULL, NULL, v, 2553, 530));
    assert(JNI(hover)(NULL, NULL, v, 1930, 530));
    assert(project_cursor(&base, &real, site).x == 1930);
    JNI(endHover)(NULL, NULL);
    assert(JNI(hover)(NULL, NULL, v, 1400, 530));
    assert(!JNI(hover)(NULL, NULL, v, 1600, 530));
    assert(*slot == (uintptr_t)on_unproject);
    assert(on_unproject(&base, &real).x == real.x);
    assert(project_cursor(&base, &real, site + 4).y == real.y);
    WorldPoint a = project_cursor(&base, &real, site);
    assert(a.x == 1400 && a.y == 530 && a.z == 1.5f);
    assert(real.x == 555 && real.y == 790 && JNI(version)(NULL, NULL) == v);
    JNI(endHover)(NULL, NULL);
    assert(*slot == (uintptr_t)unproject && !atomic_load(&hover_position));
    assert(project_cursor(&base, &real, site).x == real.x); // 另一线程已读出回调地址
    assert(JNI(hover)(NULL, NULL, v, 1580, 530));
    atomic_fetch_add(&serial, 1);
    assert(project_cursor(&base, &real, site).x == real.x);
    *slot = 42;
    JNI(endHover)(NULL, NULL);
    assert(!JNI(hover)(NULL, NULL, v + 1, 1580, 530));
    assert(*slot == 42 && !atomic_load(&hover_position));
    free((void *)base);
    base = 0;
}

// 走真实的 dispatch_action 和营地选人校验，仅在调用游戏回调时截获闭包。
static bool inspect_camp(uintptr_t b, unsigned vtable, unsigned call, void *closure);
#define invoke inspect_camp
#define HERO_VTABLE CAMP_HERO_VTABLE
#include "../../main/jni/camp_action.c"
#undef HERO_VTABLE
#undef invoke
#include "../../main/jni/raid_actions.c"

static uintptr_t display, target;
static int updates, choices;

static void original_update(void *self, float dt) {
    assert((uintptr_t)self == display && dt == (updates ? 0.25f : 0.125f));
    assert(ptr(base, UPDATE_SLOT) != (uintptr_t)on_update);
    ++updates;
}

static void *compete(void *unused) {
    (void)unused;
    JNI(clearPending)(NULL, NULL);
    assert(atomic_load(&pending_state) == CLAIMED);
    assert(!offer(atomic_load(&serial), &pending.action));
    on_update((void *)display, 0.125f); // 另一线程已取到旧入口，只透传
    return NULL;
}

static bool inspect_camp(uintptr_t b, unsigned vtable, unsigned call, void *closure) {
    uintptr_t *args = closure;
    assert(b == base && vtable == 0x11816d0 && call == 0xcdc670);
    assert(args[0] == b + vtable && args[1] == display + 0x1ce0 && args[2] == target);
    assert(ptr(b, UPDATE_SLOT) == (uintptr_t)original_update && !updates && !choices);
    ++choices;
    pthread_t worker;
    assert(!pthread_create(&worker, NULL, compete, NULL));
    assert(!pthread_join(worker, NULL));
    assert(atomic_load(&pending_state) == CLAIMED && updates == 1);
    return true;
}

static void test_interaction_selection(void) {
    uint8_t data[0x530] = {0};
    uintptr_t chosen = (uintptr_t)data;
    Raid raid = {.base = 0x10000};
    Request q = {.action = INTERACT, .selected = -1, .slot = 2};
    assert(interaction_selection(&raid, &q, 0));
    data[0x521] = 1;
    assert(!interaction_selection(&raid, &q, chosen));
    data[0x521] = 0;
    uintptr_t vtable = raid.base + 0x1159988;
    memcpy(data, &vtable, sizeof(vtable));
    q.selected = 1;
    q.key = -843138423;
    memcpy(data + 0x4c, &q.key, sizeof(q.key));
    assert(!interaction_selection(&raid, &q, chosen)); // 陷阱
    q.slot = 1;
    assert(interaction_selection(&raid, &q, chosen));
    q.slot = 0;
    assert(interaction_selection(&raid, &q, chosen));
    assert(!interaction_selection(&raid, &q, 0));
    ++q.key;
    assert(!interaction_selection(&raid, &q, chosen));
    --q.key;
    data[0x521] = 1;
    assert(!interaction_selection(&raid, &q, chosen));
    data[0x521] = 0;
    q.selected = 64;
    assert(!interaction_selection(&raid, &q, chosen));
    q.selected = 1;
    data[0] ^= 1;
    assert(!interaction_selection(&raid, &q, chosen));
}

static void test_update(void) {
    const size_t size = 0xb1a8d000;
    void *image = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    assert(image != MAP_FAILED);
    base = (uintptr_t)image;
    // 两名队员，营地技能阶段，未选技能。切人不需要调用其它游戏函数。
    display = base + 0x10000;
    uintptr_t raid = base + 0x20000, controller = base + 0x30000, hero = base + 0x40000;
    target = base + 0x50000;
    uintptr_t party[] = {hero, target};
    *(uintptr_t *)(base + 0xb1a1f668) = display;
    *(uintptr_t *)(base + 0xb1a23990) = raid;
    *(uintptr_t *)(base + 0xb1a21040) = controller;
    *(int *)(base + 0xb1a8cde4) = *(int *)(base + 0xb1a8cde8) = 8;
    *(uintptr_t *)display = base + 0x1186fe8;
    *(uintptr_t *)controller = base + 0x114d1d8;
    *(uint8_t *)(controller + 0x162) = 1;
    *(int *)(controller + 0x178) = *(int *)(display + 0x3b90) = 2;
    *(int *)(raid + 0x5098) = *(int *)(display + 0x1ce4) = SKILL_PHASE;
    *(float *)(display + 0x1d00) = 1.f;
    *(uint8_t *)(display + 0x1d04) = 1;
    *(uintptr_t *)(raid + 0x5560) = base + 0x60000;
    *(uintptr_t *)(raid + 0x3e8) = hero;
    *(uintptr_t *)(raid + 0x10) = (uintptr_t)party;
    *(uintptr_t *)(raid + 0x18) = *(uintptr_t *)(raid + 0x20) = (uintptr_t)(party + 2);
    *(uintptr_t *)hero = *(uintptr_t *)target = base + HERO_VTABLE;
    *(int *)(hero + 0x13a4) = -1;
    *(int *)(hero + 0x12f4) = 373;
    *(int *)(target + 0x12f4) = 374;
    Request q = {.action = CAMP_HERO, .actor = 373, .selected = -1, .slot = -1, .rank = 2,
                 .target = 374, .phase = SKILL_PHASE, .party = {373, 374}, .party_size = 2, .area = base + 0x60000};
    uintptr_t *slot = (uintptr_t *)(base + UPDATE_SLOT), *panel = (uintptr_t *)(base + PANEL_SLOT);
    update_raid = original_update;
    *slot = (uintptr_t)update_raid;
    uint32_t version = atomic_load(&serial);
    assert(!offer(version, &q)); // 未订阅
    *panel = (uintptr_t)on_select;
    assert(!offer(version - 1, &q));
    *slot = 42;
    assert(!offer(version, &q) && *slot == 42 && atomic_load(&pending_state) == IDLE);
    *slot = (uintptr_t)update_raid;
    assert(offer(version, &q));
    *slot = 42;
    JNI(clearPending)(NULL, NULL);
    assert(*slot == 42 && atomic_load(&pending_state) == IDLE);

    enum { CLEARED, CHANGED, EXPIRED, UNSUBSCRIBED, FOREIGN, STALE_TARGET, STALE_PARTY,
           TRANSITION, NATIVE_INPUT, DOWN, HELD, UP, VALID };
    for (int test = CLEARED; test <= VALID; ++test) {
        updates = 0;
        *slot = (uintptr_t)update_raid;
        *panel = (uintptr_t)on_select;
        version = atomic_load(&serial);
        q.target = test == STALE_TARGET ? 375 : 374;
        assert(offer(version, &q) && *slot == (uintptr_t)on_update);
        q.target = 0; // 请求必须已复制，第二次提交不得覆盖
        assert(!offer(version, &q) && !choices && !updates);
        if (test == CLEARED) JNI(clearPending)(NULL, NULL);
        if (test == CHANGED) atomic_fetch_add(&serial, 1);
        if (test == EXPIRED) pending.start -= 200;
        if (test == UNSUBSCRIBED) *panel = 42;
        if (test == FOREIGN) *slot = 42;
        if (test == STALE_PARTY) *(int *)(hero + 0x12f4) = 375;
        *(float *)(display + 0xc) = test == TRANSITION ? 0.1f : 0.f;
        *(uint8_t *)(base + 0x27dc8f9) = test == NATIVE_INPUT ? 2 : 0;
        *(uint8_t *)(base + 0x257a70e) = test == DOWN;
        *(uint8_t *)(base + 0x257a70f) = test == HELD;
        *(uint8_t *)(base + 0x257a710) = test == UP;
        version = atomic_load(&serial);
        on_update((void *)display, test == VALID ? 0.25f : 0.125f);
        assert(atomic_load(&pending_state) == IDLE && choices == (test == VALID));
        assert(*slot == (test == FOREIGN ? 42 : (uintptr_t)update_raid));
        *(int *)(hero + 0x12f4) = 373;
        on_update((void *)display, 0.25f); // 旧入口不可重放，也不再通知
        assert(updates == 2 + (test == VALID) && choices == (test == VALID));
        uint64_t count;
        assert(atomic_load(&serial) == version + (test != CLEARED));
        if (test == CLEARED) assert(eventfd_read(events, &count) == -1 && errno == EAGAIN);
        else assert(eventfd_read(events, &count) == 0 && count == 1);
    }
    assert(!munmap(image, size));
    base = 0;
}

static void *send_burst(void *unused) {
    (void)unused;
    int called = 0;
    for (int i = 0; i < 5000; ++i) {
        on_select(&called);
        log_event(128, transition, "bs_turn_select_skill", "bs_turn_start", 1);
        log_event(128, transition, "bs_turn_do_skill", "bs_turn_wait_to_do_skill", 1);
    }
    assert(called == 5000);
    return NULL;
}

int main(void) {
    format = original_format;
    select_skill = original_select;
    base = (uintptr_t)transition - STATE_FORMAT;
    events = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    assert(events >= 0);
    uint64_t count;
    char foreign[sizeof(transition)];
    memcpy(foreign, transition, sizeof(transition));
    for (int i = 0; i < 100000; ++i)
        log_event(128, transition, "bs_turn_presentation", "bs_turn_do_skill", i);
    log_event(128, foreign, "bs_turn_select_skill", "bs_turn_start", 1);
    log_event(8, transition, "bs_turn_select_skill", "bs_turn_start", 1);
    assert(eventfd_read(events, &count) == -1 && errno == EAGAIN);
    assert(JNI(version)(NULL, NULL) == 0);

    int calls = 0;
    log_event(128, transition, "bs_turn_select_skill", "bs_turn_start", 1);
    log_event(128, transition, "bs_turn_select_targets", "bs_turn_select_skill", 1);
    on_select(&calls); // 换技能但仍为状态 30
    log_event(128, transition, "bs_turn_wait_to_do_skill", "bs_turn_select_targets", 1);
    assert(calls == 1 && JNI(version)(NULL, NULL) == 4);
    assert(eventfd_read(events, &count) == 0 && count == 4);

    pthread_t workers[4];
    for (int i = 0; i < 4; ++i) assert(pthread_create(&workers[i], NULL, send_burst, NULL) == 0);
    for (int i = 0; i < 4; ++i) assert(pthread_join(workers[i], NULL) == 0);
    assert(eventfd_read(events, &count) == 0 && count == 40000);
    assert(JNI(version)(NULL, NULL) == 40004);
    assert(eventfd_read(events, &count) == -1 && errno == EAGAIN);
    log_event(128, transition, "bs_create", "bs_none", 0);
    log_event(128, transition, "bs_none", "bs_check_for_loot", 0);
    assert(eventfd_read(events, &count) == 0 && count == 2);
    static const char ready[] = "as_raid_start_done_loading - RaidStartDoneLoading() %f\n";
    base = (uintptr_t)ready - RAID_READY_FORMAT;
    log_event(8, ready, 0.7);
    log_event(128, ready, 0.7);
    int deleted = 0;
    delete_raid_display = original_select;
    on_raid_delete(&deleted);
    assert(deleted == 1 && eventfd_read(events, &count) == 0 && count == 2);
    unsigned char prop[0x128] = {0};
    set_active = original_active;
    on_active(prop, 1); // disabled
    prop[0x10] = 1;
    for (int i = 0; i < 100000; ++i) on_active(prop, 1);
    assert(prop[0x121] == 1 && eventfd_read(events, &count) == 0 && count == 1);
    on_active(prop, 0);
    torch_modified = original_torch;
    int response = 7;
    assert(on_torch(&calls, &response) == 7 && calls == 2);
    assert(eventfd_read(events, &count) == 0 && count == 2);
    int intro = 0, meal = 0, resume = 0, outro = 0;
    camp_intro = camp_meal = camp_resume = camp_outro = original_select;
    on_camp_intro(&intro);
    on_camp_meal(&meal);
    static const char skill[] = "/camp/skill/%s";
    base = (uintptr_t)skill - CAMP_SKILL_FORMAT;
    log_event(64, skill, "encourage");
    on_camp_resume(&resume);
    on_camp_outro(&outro);
    assert(intro == 1 && meal == 1 && resume == 1 && outro == 1);
    assert(eventfd_read(events, &count) == 0 && count == 5);
    uintptr_t ids[] = { AREA_FORMAT, TILE_FORMAT, CONTROL_FORMAT, INPUT_FORMAT };
    for (size_t i = 0; i < sizeof(ids) / sizeof(*ids); ++i) {
        base = (uintptr_t)ready - ids[i];
        log_event(128, ready, 1.0);
    }
    assert(eventfd_read(events, &count) == 0 && count == 4);
    uint32_t request = atomic_load(&serial);
    notify(); // 选技期间原版先切换状态
    notify_event(true, request);
    assert((uint32_t)JNI(selectionSource)(NULL, NULL, request + 2) == request);
    assert((uint32_t)JNI(selectionSource)(NULL, NULL, request + 1) == request + 1);
    notify(); // 后来的事件即便还在同一技能，也不能接管快划
    assert((uint32_t)JNI(selectionSource)(NULL, NULL, request + 3) == request + 3);
    assert(eventfd_read(events, &count) == 0 && count == 3);
    test_slots();
    test_dim();
    test_interaction_selection();
    test_update();
    test_hover();
    close(events);
    puts("Raid lifetime, camp events, filtering, merging, concurrency, slot rollback, torch, raid actions and monster hover: OK");
    return 0;
}
