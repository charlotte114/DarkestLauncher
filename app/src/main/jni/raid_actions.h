#pragma once
#include <stdint.h>
#include <stdbool.h>
#include <string.h>

// 与 Kotlin RaidCommand 的动作编号一致。游戏线程只用标识重新查找对象，不解引用请求里的地址。
enum Action { SKILL = 1, MOVE, PASS, CANCEL, ENEMY, ALLY, SWAP, HERO, INTERACT,
              MEAL, CAMP_SKILL, CAMP_CANCEL, CAMP_HERO, REST };
typedef struct {
    int action, actor, selected, slot, target, rank, count, round, turn, phase, points, food, amount;
    int key, mode, party[4], party_size;
    uintptr_t area, prop, monster_class;
} Request;

typedef struct {
    uintptr_t base, raid, display, hero, party[4];
    int size, index; // 当前队伍人数、底栏英雄的零基下标
} Raid;

// 引擎线程中的当次有效对象。用 memcpy 兼容非对齐字段及别名规则。
#define FIELD_READER(name, type) \
    static inline type name(uintptr_t p, unsigned offset) { \
        type v; memcpy(&v, (const void *)(p + offset), sizeof(v)); return v; \
    }
FIELD_READER(ptr, uintptr_t)
FIELD_READER(i32, int32_t)
FIELD_READER(u8, uint8_t)
FIELD_READER(f32, float)
#undef FIELD_READER

static inline bool vector_size(uintptr_t p, unsigned offset, unsigned stride, unsigned max, int *size) {
    uintptr_t start = ptr(p, offset), end = ptr(p, offset + 8);
    if (end < start || end > ptr(p, offset + 16) || end - start > max * stride ||
        (end - start) % stride || (end != start && (start < 0x10000 || start % 4))) return false;
    *size = (int)((end - start) / stride);
    return true;
}

static inline bool invoke(uintptr_t base, unsigned vtable, unsigned call, void *closure) {
    if (ptr(base, vtable + 0x30) != base + call) return false;
    ((void (*)(void *))(base + call))(closure);
    return true;
}

bool dispatch_action(uintptr_t b, uintptr_t display, const Request *q);
bool camp_action(const Raid *r, const Request *q);
bool combat_action(const Raid *r, const Request *q);
bool explore_action(const Raid *r, const Request *q);
