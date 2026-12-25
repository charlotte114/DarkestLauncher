// Linux 离线验证：使用内存中的假回调，不加载游戏或安装 Hook。
// cc -std=c11 -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" app/src/test/native/battle_events_test.c -ldl -pthread -o /tmp/battle_events_test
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
    for (int i = 0; i < 6; ++i) {
        assert(JNI(dim)(NULL, NULL, version));
        if (i == 0) JNI(clearPending)(NULL, NULL);
        if (i == 1) atomic_store(&dim_request, (uint64_t)(uint32_t)version << 32 | (millis() - 200u));
        flags[1] = i == 2;
        flags[2] = i == 3;
        if (i == 5) atomic_fetch_add(&serial, 1);
        void *display = i == 4 ? image : overlay;
        on_light(overlay, display, NULL, display);
        assert(!flags[0] && flags[1] == (i == 2) && flags[2] == (i == 3));
        assert(!atomic_load(&dim_request) && dim_inputs == 1);
    }
    assert(renders == 7);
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

static int clicks, toggles;
static _Alignas(8) unsigned char button[0x20];
static void inspect_click(void *closure) {
    unsigned char *p = closure;
    ++clicks;
    if (p == button) return;
    ++toggles;
    assert(p[0x18] == 0 && button[0x18] == 1);
    for (int i = 0; i < 0x20; ++i) if (i != 0x18) assert(p[i] == button[i]);
}

static void test_cancel(void) {
    const size_t size = 0xb1a24000;
    void *image = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    assert(image != MAP_FAILED);
    base = (uintptr_t)image;
    select_skill = inspect_click;
    _Alignas(8) unsigned char raid[0x50a0] = {0}, hero[0x13e8] = {0};
    *(unsigned char **)(base + 0xb1a23990) = raid;
    *(unsigned char **)(raid + 0x3e8) = hero;
    *(uintptr_t *)hero = base + 0x11695c8;
    *(int *)(hero + 0x12f4) = 373;
    memset(button, 0x53, sizeof(button));
    jint version = JNI(version)(NULL, NULL);
    assert(!JNI(armCancel)(NULL, NULL, version, 373, 0)); // 未订阅
    *(uintptr_t *)(base + PANEL_SLOT) = (uintptr_t)on_select;
    assert(!JNI(armCancel)(NULL, NULL, version - 1, 373, 0));
    assert(!JNI(armCancel)(NULL, NULL, version, 373, -1));
    assert(!JNI(armCancel)(NULL, NULL, version, 373, 8));
    for (int i = 0; i < 13; ++i) {
        version = JNI(version)(NULL, NULL);
        int slot = i == 12 ? 7 : 1;
        *(uintptr_t *)button = base + PANEL_VTABLE + (i == 9 ? 8 : 0);
        button[0x18] = i != 10;
        *(int *)(button + 0x14) = i == 6 ? 2 : slot;
        *(int *)(hero + 0x13a0) = i == 5 ? -1 : slot;
        *(uintptr_t *)(hero + 0x8e0) = i == 7 ? 0 : 0x20000;
        *(unsigned char **)(raid + 0x4920) = i == 8 ? NULL : hero;
        *(int *)(raid + 0x4ac0) = i == 4 ? 29 : 30;
        assert(JNI(armCancel)(NULL, NULL, version, i == 3 ? 374 : 373, slot));
        assert(!JNI(armCancel)(NULL, NULL, version, 374, 3));
        assert(clicks == i * 2); // 预约本身不调用游戏
        if (i == 0) JNI(clearPending)(NULL, NULL);
        if (i == 1) atomic_fetch_add(&serial, 1);
        if (i == 2) atomic_store(&cancel_request, (uint64_t)(uint32_t)version << 32 | (millis() - 200u));
        on_select(button);
        assert(!atomic_load(&cancel_request));
        on_select(button); // 下一次真实点击必须不受影响
        assert(toggles == (i < 11 ? 0 : i - 10));
        assert(button[0x18] == (i != 10));
    }
    assert(clicks == 26 && toggles == 2);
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
    test_slots();
    test_dim();
    test_cancel();
    test_hover();
    close(events);
    puts("Raid lifetime, camp events, filtering, merging, concurrency, slot rollback, torch, cancel and monster hover: OK");
    return 0;
}
