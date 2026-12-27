// 仅在已校验的 2.2.2 游戏线程执行。回调捕获量只在本次调用栈上有效。
#include "raid_actions.h"

#define HERO_VTABLE 0x11695c8
#define MONSTER_VTABLE 0x116b2c0
#define PANEL_VTABLE 0x11835c8
#define PANEL_CALL 0xd00ee0

typedef int (*Predicate)(uintptr_t);
typedef int (*CanTarget)(uintptr_t, uintptr_t, uintptr_t);

static bool same_address(uintptr_t p, uintptr_t expected) {
    return (p & UINT64_C(0x0000ffffffffffff)) == expected;
}

// 0xb4d7d0 根据装备、等级和当前姿态生成本次的原生技能列，紧随其后的是移动槽。
// 与 0xd00f5c 一样用游戏的 sized delete 释放临时向量，不把其存储交给 Android 分配器。
static uintptr_t skill_at(const Raid *r, const Request *q) {
    if (q->count < 0 || q->count > 64 || q->slot < 0 || q->slot > q->count ||
        i32(r->hero, 0x11b0) != q->mode) return 0;
    uintptr_t v[3] = {0};
    ((void (*)(void *, uintptr_t))(r->base + 0xb4d7d0))(v, r->hero);
    int count;
    uintptr_t skill = 0;
    if (vector_size((uintptr_t)v, 0, 8, 64, &count) && count == q->count) {
        if (q->slot == count) {
            uintptr_t cls = ptr(r->hero, 0x1298);
            if (cls && u8(cls + 0xbf0, 0x521)) skill = cls + 0xbf0;
        } else {
            uintptr_t s = ptr(v[0], q->slot * 8);
            if (s && ptr(s, 0) == r->base + 0x1159988 && i32(s, 0x4c) == q->key) skill = s;
        }
    }
    if (v[0]) ((void (*)(uintptr_t, uintptr_t))(r->base + 0xe659a0))(v[0], v[2] - v[0]);
    return skill;
}

static bool select_slot(const Raid *r, const Request *q, bool battle) {
    // Panel_Banner::ShowBattle，0xd00ea0 复制的 32 字节闭包。+18 只控制同槽重复选择。
    struct { uintptr_t vtable, panel; int enabled, slot, keep, pad; } closure = {
        r->base + PANEL_VTABLE, ptr(r->display, 0x2d98), battle, q->slot, battle && q->action != CANCEL, 0
    };
    if (!closure.panel) return false;
    // 该调用槽常驻 on_select。直接执行已校验原函数，统一由请求出口发一次刷新通知。
    ((void (*)(void *))(r->base + PANEL_CALL))(&closure);
    return true;
}

static uintptr_t teammate(const Raid *r, const Request *q) {
    if (q->rank < 1 || q->rank > r->size) return 0;
    uintptr_t target = r->party[q->rank - 1];
    return i32(target, 0x12f4) == q->target ? target : 0;
}

static bool swap_target(const Raid *r, const Request *q, uintptr_t target) {
    // b29700 按最低置位下标访问队伍。同位是跳过，绝不能用它代替非法换位。
    return target && target != r->hero && u8(target, 0x115) == 1 &&
        i32(target, 0x1018) == (1 << (q->rank - 1)) && i32(r->hero, 0x1018) == (1 << r->index);
}

// 战后可能保留最后一击的技能。只允许同一个非移动技能下的门和奇物，不清空或重选技能。
static bool interaction_selection(const Raid *r, const Request *q, uintptr_t chosen) {
    if (q->selected == -1) return !chosen || u8(chosen, 0x521) == 0;
    return (q->slot == 0 || q->slot == 1) && q->selected >= 0 && q->selected < 64 && chosen &&
        ptr(chosen, 0) == r->base + 0x1159988 && u8(chosen, 0x521) == 0 && i32(chosen, 0x4c) == q->key;
}

// 0xd5aa48 的 W 和控制器共用此分支。仅允许当下的首个候选，不提交方向或键值。
static bool interact(const Raid *r, const Request *q) {
    if (!q->prop || q->slot < 0 || q->slot > 2 || i32(r->display, 0x2aa0)) return false;
    uintptr_t prop = ((uintptr_t (*)(void))(r->base + 0xd80090))();
    if (!prop || !same_address(prop, q->prop) || i32(prop, 0xc) != q->slot ||
        ptr(prop, 0) != r->base + (q->slot == 1 ? 0x116caf8 : 0x116c968)) return false;
    if (q->slot == 2) {
        typedef int (*Trap)(uintptr_t, uintptr_t);
        return ((Trap)(r->base + 0xd7faf0))(r->display, prop) & 1;
    }
    typedef int (*Use)(uintptr_t, uintptr_t, int, int);
    return ((Use)(r->base + 0xd7f910))(r->display, prop, 0, 1) & 1;
}

bool explore_action(const Raid *r, const Request *q) {
    uintptr_t area = ptr(r->raid, 0x5560);
    int tiles;
    if (!area || !vector_size(area, 0, 0xc8, 256, &tiles) || !tiles ||
        !(((Predicate)(r->base + 0xd7f610))(r->display) & 1) ||
        i32(r->hero, 0x13a0) != q->selected || i32(r->hero, 0x11b0) != q->mode) return false;
    uintptr_t chosen = ptr(r->hero, 0x8e0);
    if (q->action == INTERACT) return interaction_selection(r, q, chosen) && interact(r, q);
    bool moving = chosen && u8(chosen, 0x521) == 1;
    if (moving ? q->selected != q->count : q->selected != -1) return false;
    uintptr_t t = teammate(r, q);
    if (q->action == HERO && !moving && t && t != r->hero) {
        // 原版回调同时同步队员和 RaidDisplay 的反序游标，下一次 Update 不会跳回。
        uintptr_t closure[] = {r->base + 0x1187918, r->display, t};
        return invoke(r->base, 0x1187918, 0xd6c6d0, closure);
    }
    if (q->slot != q->count || r->size < 2 || (u8(r->display, 0x3bfb) & 1) ||
        (u8(r->display, 0x3bf9) & 1)) return false;
    uintptr_t move = skill_at(r, q);
    if (!move || (moving && chosen != move)) return false;
    if (q->action == MOVE) return select_slot(r, q, false);
    if (q->action == SWAP && moving && swap_target(r, q, t)) {
        uintptr_t closure[] = {r->base + 0x1187898, t};
        return invoke(r->base, 0x1187898, 0xd6c8b0, closure);
    }
    return false;
}

// ShowBattle 0xcfd110。当前英雄 vtable +18 返回空，+28 返回自身。d4b0f0 还检查
// 双方角色的动画、显示队列及限制行动的特殊状态，状态 29/30 本身不会授予输入许可。
static bool player_turn(const Raid *r, const Request *q) {
    uintptr_t raid = r->raid, h = r->hero;
    int state = i32(raid, 0x4ac0), n;
    if ((state != 29 && state != 30) || (u8(raid, 0x48fc) & 1) || (u8(raid, 0x4b2a) & 1) ||
        i32(raid, 0x4ac4) || i32(raid, 0x4ac8) || ptr(raid, 0x4920) != h ||
        i32(raid, 0x48f8) != q->round || i32(raid, 0x48f0) != q->turn ||
        !vector_size(raid, 0x4870, 24, 128, &n) || q->turn < 0 || q->turn >= n ||
        ptr(ptr(raid, 0x4870), q->turn * 24) != h || (u8(h, 0x1ba) & 1) || (u8(h, 0x1288) & 1) ||
        (i32(h, 0x1028) && i32(h, 0x102c)) || i32(h, 0x1018) != (1 << r->index) ||
        i32(h, 0x11b0) != q->mode || (state == 29 ? -1 : i32(h, 0x13a0)) != q->selected ||
        (state == 30 && ((q->selected == -1) != (ptr(h, 0x8e0) == 0)))) return false;
    return ((Predicate)(r->base + 0xd4b0f0))(r->display) & 1;
}

static bool permitted_skill(const Raid *r, uintptr_t s) {
    // 0xcfd7f0：原版次数、姿态禁用、血量门槛。读取本次判定的局部结果。
    _Alignas(8) uint8_t limits[0x20] = {0};
    typedef void (*Limits)(void *, uintptr_t, uintptr_t, uintptr_t);
    ((Limits)(r->base + 0xb0e8f0))(limits, r->raid + 0x4850, r->hero, s);
    return !limits[0] && limits[8] && limits[16] && limits[24] &&
        ((i32(s, 0x3a4) & i32(r->hero, 0x1018)) || (((Predicate)(r->base + 0x9c6620))(r->hero) & 1));
}

static bool valid_target(const Raid *r, uintptr_t skill, uintptr_t t) {
    // 0xd5bed4 / 0xd5d4e8。站位、自身、守护等限制由游戏的同一判定处理。
    if (!(((CanTarget)(r->base + 0x9cf8d0))(skill, r->hero, t) & 1)) return false;
    if (f32(t, 0xc20) != 0 && u8(r->hero, 0x127e) == 1) {
        int n;
        if (!vector_size(skill, 0x3d0, 8, 512, &n)) return false;
        for (int i = 0; i < n; i++) {
            uintptr_t effect = ptr(ptr(skill, 0x3d0), 8 * i);
            if (!effect || i32(effect, 0x158) > 0) return false;
        }
    }
    return true;
}

static bool apply_target(const Raid *r, const Request *q, uintptr_t s, uintptr_t t) {
    uintptr_t b = r->base, h = r->hero;
    if (!t || q->slot != q->selected || ptr(h, 0x8e0) != s || ptr(h, 0x8f0) != ptr(h, 0x8f8) ||
        !valid_target(r, s, t)) return false;
    if (q->action == SWAP && swap_target(r, q, t)) {
        uintptr_t closure[] = {b + 0x11812d0, h, t};
        return invoke(b, 0x11812d0, 0xcd73e0, closure);
    }
    if (q->action == ALLY && (t == h || u8(t, 0xf5) == 1)) {
        uintptr_t closure[] = {b + 0x1181350, h, t, s, r->display};
        return invoke(b, 0x1181350, 0xcd7300, closure);
    }
    if (q->action == ENEMY && u8(t, 0xd5) == 1) {
        uintptr_t closure[] = {b + 0x1181450, s, h, t};
        return invoke(b, 0x1181450, 0xcd7140, closure);
    }
    return false;
}

bool combat_action(const Raid *r, const Request *q) {
    if (!player_turn(r, q)) return false;
    if (q->action == PASS) {
        if (i32(r->raid, 0x4f68) != -1) return false;
        uintptr_t closure[] = {r->base + 0x1183548, r->display, 1};
        return invoke(r->base, 0x1183548, 0xd012f0, closure);
    }
    uintptr_t s = skill_at(r, q);
    if (!s) return false;
    if (q->action == CANCEL) {
        return q->selected == q->slot && ptr(r->hero, 0x8e0) == s && select_slot(r, q, true);
    }
    bool move = q->slot == q->count;
    if (move != (q->action == MOVE || q->action == SWAP) || !permitted_skill(r, s)) return false;
    bool friendly = move || u8(s, 0x90) == 1;
    if (q->action == ALLY || q->action == SWAP) {
        return friendly && apply_target(r, q, s, teammate(r, q));
    }
    if (q->action != ENEMY && q->action != SKILL && q->action != MOVE) return false;
    if (q->action == ENEMY && friendly) return false;
    int n = r->size, rank = 1;
    if (!friendly && !vector_size(r->raid, 0x4888, 8, 4, &n)) return false;
    for (int i = 0; i < n; i++) {
        uintptr_t t = friendly ? r->party[i] : ptr(ptr(r->raid, 0x4888), 8 * i);
        if (!t || ptr(t, 0) != r->base + (friendly ? HERO_VTABLE : MONSTER_VTABLE)) return false;
        if (q->action == ENEMY) {
            uintptr_t cls = ptr(t, 0x13e0);
            if (!cls || ptr(cls, 0) != r->base + 0x1159ca0) return false;
            int size = i32(cls, 0xd8);
            if (size < 1 || size > 5 - rank) return false;
            if (rank == q->rank && i32(t, 0x1294) == q->target)
                return same_address(cls, q->monster_class) && apply_target(r, q, s, t);
            rank += size;
        } else if (valid_target(r, s, t)) {
            // 就像原版底栏，至少有一个合法目标才能选技。此处不替玩家选择目标。
            return select_slot(r, q, true);
        }
    }
    return false;
}

bool dispatch_action(uintptr_t b, uintptr_t display, const Request *q) {
    if (!display || ptr(b, 0xb1a1f668) != display || ptr(display, 0) != b + 0x1186fe8 ||
        i32(b, 0xb1a8cde4) != 8 || i32(b, 0xb1a8cde8) != 8 || i32(display, 0x3590) ||
        ptr(display, 0x3d90) || ptr(display, 0x2e10) || i32(display, 0x2b70) ||
        (i32(display, 0x31f0) & ~4)) return false;
    uintptr_t raid = ptr(b, 0xb1a23990), c = ptr(b, 0xb1a21040);
    if (!raid || !c || ptr(c, 0) != b + 0x114d1d8 || u8(c, 0x162) != 1 ||
        i32(raid, 0x5098) != q->phase) return false;
    bool battle = i32(raid, 0x4ac0) != 0;
    int state = i32(c, 0x178);
    if (state != -1 && (battle ? (state != 0 && state != 1) : state != 2)) return false;
    if (battle ? (q->phase || q->area) : (!q->area || !same_address(ptr(raid, 0x5560), q->area) ||
        i32(display, 0x3b90) != 2)) return false;
    Raid r = {.base = b, .raid = raid, .display = display, .hero = ptr(raid, 0x3e8), .index = -1};
    if (!vector_size(raid, 0x10, 8, 4, &r.size) || r.size != q->party_size) return false;
    for (int i = 0; i < r.size; i++) {
        uintptr_t h = ptr(ptr(raid, 0x10), 8 * i);
        if (!h || ptr(h, 0) != b + HERO_VTABLE || i32(h, 0x12f4) != q->party[i]) return false;
        for (int j = 0; j < i; j++) if (q->party[i] == q->party[j]) return false;
        if (h == r.hero) r.index = i;
        r.party[i] = h;
    }
    if (r.index < 0 || q->party[r.index] != q->actor) return false;
    if (battle) return combat_action(&r, q);
    if (q->phase) return camp_action(&r, q);
    return explore_action(&r, q);
}
