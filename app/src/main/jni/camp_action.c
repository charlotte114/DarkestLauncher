#include "raid_actions.h"
#include <stddef.h>

enum {
    MEAL_PHASE = 3, SKILL_PHASE = 6,
    MEAL_VTABLE = 0x1181950, SKILL_VTABLE = 0x11836c8,
    HERO_VTABLE = 0x11816d0, REST_VTABLE = 0x1181ad0
};

// 0xcdf18c：第二次确认的回调捕获实际食量和整份档位参数。
typedef struct {
    uintptr_t vtable, display;
    uint8_t enough;
    float amount;
    int32_t slot;
    uint8_t options[12];
    uintptr_t camp;
} Meal;
_Static_assert(offsetof(Meal, amount) == 0x14 && offsetof(Meal, options) == 0x1c &&
               offsetof(Meal, camp) == 0x28 && sizeof(Meal) == 0x30, "meal callback ABI");

static uintptr_t meal_option(uintptr_t base, int slot) {
    if ((unsigned)slot >= 4 || ptr(base, 0xb1a7d370) != 4) return 0;
    uintptr_t node = ptr(base, 0xb1a7d368);
    for (int i = 0; i < 4 && node >= 0x10000; ++i) {
        int key = i32(node, 0x1c);
        if (key == slot) return node + 0x20;
        node = ptr(node, key < slot ? 8 : 0);
    }
    return 0;
}

static bool meal(const Raid *r, const Request *q, uintptr_t camp) {
    int count, food = 0, provisions = i32(r->base, 0xb19fdc48);
    uintptr_t option = meal_option(r->base, q->slot);
    if (q->selected != -1 || !option || !provisions ||
        !vector_size(r->raid, 0x228, 0x580, 128, &count)) return false;
    uintptr_t item = ptr(r->raid, 0x228);
    for (int i = 0; i < count; ++i, item += 0x580) {
        int n = i32(item, 0);
        if (n <= 0 || i32(item, 0x44) != provisions) continue;
        if (n > INT32_MAX - food) return false;
        food += n;
    }
    if (food != q->food || q->amount < 0 || q->amount > food) return false;

    float appetite = 0;
    for (int i = 0; i < r->size; ++i) {
        float need = 1.0f + f32(r->party[i], 0xbc4);
        appetite += need < 0 ? 0 : need;
    }
    float need = appetite * f32(option, 0);
    if (!(need >= 0 && need <= 9999) || (int)(need + 0.5f) != q->amount) return false;
    Meal callback = {r->base + MEAL_VTABLE, r->display, 1, (float)q->amount, q->slot, {0}, camp};
    memcpy(callback.options, (const void *)option, sizeof(callback.options));
    return invoke(r->base, MEAL_VTABLE, 0xce43f0, &callback);
}

// 0xb39cd0 和 0xd01b70 都按装备索引、键和等级无界查表。先验证同一条查找路径。
static uintptr_t definition(const Raid *r, uintptr_t hero, int slot) {
    uintptr_t cls = ptr(hero, 0x1298), library = ptr(r->base, 0xb1a6cb38);
    int index = i32(ptr(hero, 0x1310), slot * 4), keys, levels, groups;
    if (cls < 0x10000 || library < 0x10000 || index < 0 ||
        !vector_size(cls, 0x1120, 4, 256, &keys) || index >= keys ||
        !vector_size(hero, 0x1328, 4, 256, &levels) || index >= levels ||
        !vector_size(library, 0, 24, 512, &groups)) return 0;
    int key = i32(ptr(cls, 0x1120), index * 4), level = i32(ptr(hero, 0x1328), index * 4);
    uintptr_t group = ptr(library, 0);
    for (int i = 0; i < groups; ++i, group += 24) {
        if (!vector_size(group, 0, 0x78, 128, &levels) || !levels) return 0;
        uintptr_t first = ptr(group, 0);
        if (i32(first, 0x48) != key) continue;
        if (level < 0 || level >= levels) return 0;
        uintptr_t skill = first + 0x78 * level;
        return i32(skill, 0x48) == key && i32(skill, 0x50) >= 0 ? skill : 0;
    }
    return 0;
}

// 原版以当前时间和 (英雄 GUID, 技能键) 的已用次数决定许可。
static bool available(const Raid *r, uintptr_t hero, int slot) {
    typedef uint32_t (*Check)(uintptr_t, uintptr_t, int, uint32_t *);
    uint32_t flags = 0;
    return ((Check)(r->base + 0xb39cd0))(r->raid + 0x5080, hero, slot, &flags) & 1;
}

static bool can_rest(const Raid *r, int points) {
    if ((uint32_t)points <= (uint32_t)i32(r->base, 0xb1a7d61c) ||
        (uint32_t)r->size <= (uint32_t)i32(r->base, 0xb1a7d620)) return true;
    for (int i = 0; i < r->size; ++i) {
        uintptr_t hero = r->party[i];
        int count;
        if (!vector_size(hero, 0x1310, 4, 64, &count)) return false;
        for (int slot = 0; slot < count; ++slot) {
            if (!definition(r, hero, slot) || available(r, hero, slot)) return false;
        }
    }
    return true;
}

static bool usable(const Raid *r, int slot, int mode, const int *key) {
    uintptr_t skill = definition(r, r->hero, slot);
    int individual = i32(r->base, 0xb1963588), count;
    if (!skill || (key && i32(skill, 0x48) != *key) || !individual ||
        !vector_size(skill, 0x58, 0xf8, 128, &count)) return false;
    uintptr_t effect = ptr(skill, 0x58);
    bool targeted = false;
    for (int i = 0; i < count; ++i, effect += 0xf8) {
        if (i32(effect, 0x40) == individual) {
            targeted = true;
            break;
        }
    }
    return mode == targeted && (!targeted || r->size > 1) && available(r, r->hero, slot);
}

static bool choose_hero(const Raid *r, const Request *q, uintptr_t camp) {
    if (q->slot != q->selected || q->rank < 1 || q->rank > r->size) return false;
    uintptr_t target = r->party[q->rank - 1];
    if (target == r->hero || i32(target, 0x12f4) != q->target ||
        (q->selected != -1 && u8(target, 0xf5) != 1)) return false;
    for (int i = 0; i < r->size; ++i) {
        if (i != q->rank - 1 && i32(r->party[i], 0x12f4) == q->target) return false;
    }
    // 0xce1144 在原版更新时消费目标，按当前选槽决定切人或结算。
    uintptr_t callback[] = {r->base + HERO_VTABLE, camp, target};
    return invoke(r->base, HERO_VTABLE, 0xcdc670, callback);
}

bool camp_action(const Raid *r, const Request *q) {
    uintptr_t camp = r->display + 0x1ce0;
    if (i32(r->display, 0x3b90) != 2 || i32(r->display, 0x2b70) != 0 ||
        i32(camp, 4) != q->phase || u8(camp, 0) || u8(camp, 8) || ptr(camp, 0x10) ||
        f32(camp, 0x18) != 0 || i32(r->raid, 0x509c) != q->points ||
        i32(r->hero, 0x13a4) != q->selected) return false;
    if (q->phase == MEAL_PHASE) return q->action == MEAL && meal(r, q, camp);
    int count;
    if (q->phase != SKILL_PHASE || q->points < 0 || u8(camp, 0x24) != 1 || f32(camp, 0x20) != 1 ||
        !vector_size(r->hero, 0x1310, 4, 4, &count) || count != q->count ||
        q->selected < -1 || q->selected >= count) return false;

    if (q->action == REST) {
        if (q->selected != -1 || !can_rest(r, q->points)) return false;
        uintptr_t callback[] = {r->base + REST_VTABLE, camp, r->display};
        return invoke(r->base, REST_VTABLE, 0xce3fb0, callback);
    }
    if (q->action == CAMP_HERO) {
        if (q->selected != -1 && !usable(r, q->selected, 1, &q->key)) return false;
        return choose_hero(r, q, camp);
    }
    if ((q->action != CAMP_SKILL && q->action != CAMP_CANCEL) || q->slot < 0 || q->slot >= count ||
        (q->action == CAMP_CANCEL && q->slot != q->selected)) return false;
    // 原版同槽取消，异槽改选。取消后 +0x13a8 可能仍是上一个槽。
    if (q->selected != -1 && q->selected != q->slot && !usable(r, q->selected, 1, NULL)) return false;
    if ((q->selected == q->slot && q->mode != 1) || !usable(r, q->slot, q->mode, &q->key)) return false;
    struct {
        uintptr_t vtable, panel;
        int32_t selected, slot, index;
    } callback = {r->base + SKILL_VTABLE, ptr(r->display, 0x2d98), q->selected, q->slot, r->index};
    return invoke(r->base, SKILL_VTABLE, 0xd01b70, &callback);
}
