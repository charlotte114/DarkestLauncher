package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SlotModsTest {
    private fun mod(id: String, title: String = id, enabled: Boolean = true) = ModInfo(
        dir = File("/mods/$id"), title = title, version = "", workshopId = "",
        language = "", tags = emptyList(), description = "", iconFile = null,
        enabled = enabled, prepared = true, fileCount = 0, sizeBytes = 0L, modified = 0L,
        notes = emptyList(), logicalName = id,
    )

    @Test
    fun existingSaveUsesPersistGameOrderNotOtherSlotOrDiskHiddenState() {
        val mods = listOf(mod("a", "Alpha"), mod("b", "Beta"), mod("c", "Gamma"), mod("d", "Delta"))
        val st = SlotMods.resolve(
            mods = mods,
            hasSave = true,
            saveModNames = listOf("Gamma", "Alpha"), // 存档里只启用了这两个，顺序是 Gamma 在前
            savedOrder = listOf("a", "b", "c", "d"), // 旧的列表顺序里 a 在 c 前面，不应覆盖存档真相
            savedEnabled = null,
            presetDirty = false,
            defaultNewEnabledIds = listOf("a", "b", "c"),
        )
        assertEquals(listOf("c", "a"), st.enabledIds)
        assertEquals(listOf("c", "a", "b", "d"), st.orderIds)
    }

    @Test
    fun dirtyPresetOverridesPersistUntilWrittenThenClears() {
        val mods = listOf(mod("a", "Alpha"), mod("b", "Beta"))
        val preset = SlotMods.resolve(
            mods = mods, hasSave = true, saveModNames = listOf("Alpha"),
            savedOrder = listOf("b", "a"), savedEnabled = listOf("b", "a"), presetDirty = true,
            defaultNewEnabledIds = listOf("a"),
        )
        assertEquals(listOf("b", "a"), preset.enabledIds)

        // 落盘后 presetDirty 清 false，回到以存档内容为准
        val after = preset.copy(enabledIds = listOf("b", "a"))
        assertEquals(after.enabledIds, SlotMods.resolve(
            mods = mods, hasSave = true, saveModNames = listOf("Beta", "Alpha"),
            savedOrder = listOf("b", "a"), savedEnabled = listOf("b", "a"), presetDirty = false,
            defaultNewEnabledIds = listOf("a"),
        ).enabledIds)
    }

    @Test
    fun newSaveWithoutExplicitConfigUsesDefaultAndExplicitEmptyMeansAllOff() {
        val mods = listOf(mod("a"), mod("b"), mod("c", enabled = false))
        val fresh = SlotMods.resolve(
            mods = mods, hasSave = false, saveModNames = emptyList(),
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
            defaultNewEnabledIds = listOf("a", "b"),
        )
        assertEquals(listOf("a", "b"), fresh.enabledIds)

        val explicitOff = SlotMods.resolve(
            mods = mods, hasSave = false, saveModNames = emptyList(),
            savedOrder = emptyList(), savedEnabled = emptyList(), presetDirty = true,
            defaultNewEnabledIds = listOf("a", "b"),
        )
        assertEquals(emptyList<String>(), explicitOff.enabledIds)
    }

    @Test
    fun newSlotWithoutPresetDoesNotInheritPhysicallyEnabledMods() {
        val state = SlotMods.resolve(
            mods = listOf(mod("a"), mod("b", enabled = false), mod("c")),
            hasSave = false, saveModNames = emptyList(),
            savedOrder = listOf("c", "a"), savedEnabled = null, presetDirty = false,
        )
        assertEquals(emptyList<String>(), state.enabledIds)
        assertEquals(listOf("c", "a", "b"), state.orderIds)
    }

    @Test
    fun newSlotUsesPresetOrderAndDropsDuplicateAndUninstalledIds() {
        val state = SlotMods.resolve(
            mods = listOf(mod("a"), mod("b"), mod("c", enabled = false)),
            hasSave = false, saveModNames = emptyList(),
            savedOrder = listOf("gone", "a", "b", "c"),
            savedEnabled = listOf("c", "gone", "a", "c"), presetDirty = false,
        )
        assertEquals(listOf("c", "a"), state.enabledIds)
        assertEquals(listOf("c", "a", "b"), state.orderIds)
        assertTrue(state.missingNames.isEmpty())
    }

    @Test
    fun existingSaveKeepsMissingNamesInSaveOrderAndIgnoresCleanPreset() {
        val state = SlotMods.resolve(
            mods = listOf(mod("a", "Alpha"), mod("b", "Beta"), mod("c", "Gamma")),
            hasSave = true, saveModNames = listOf("Lost Z", "Gamma", "Lost A", "Alpha"),
            savedOrder = listOf("a", "b", "c"), savedEnabled = listOf("b"), presetDirty = false,
        )
        assertEquals(listOf("c", "a"), state.enabledIds)
        assertEquals(listOf("c", "a", "b"), state.orderIds)
        assertEquals(listOf("Lost Z", "Lost A"), state.missingNames)
    }

    @Test
    fun mapNamesToIdsMatchesExactTitleOnlyWithoutFolderOrTrimFallback() {
        val mods = listOf(mod("dirA", "Title A"), mod("dirB", "Title B"), mod("emptyTitle", ""))
        val missing = mutableListOf<String>()
        val ids = SlotMods.mapNamesToIds(
            listOf("Title B", "Title A", "Title B", "missing_mod", "dirA", "emptyTitle", "Title A "),
            mods, missing,
        )
        // 目录名 id、空 Title 的目录名兜底、带尾空格不匹配 Title 的字符串都不会误映射
        assertEquals(listOf("dirB", "dirA"), ids)
        assertEquals(listOf("missing_mod", "dirA", "emptyTitle", "Title A "), missing)
    }

    @Test
    fun trimCollisionMappingIsDeterministicAndIndependentOfPhysicalVisibilityOrder() {
        val tA = mod("dirA", "Foo ", enabled = true)
        val tB = mod("dirB", "Foo", enabled = false)
        // 存档 name="Foo" 精确匹配 B 的 Title；即使 A 排在列表前或 A 物理启用 B 隐藏，也不能错给 A
        for (order in listOf(listOf(tA, tB), listOf(tB, tA))) {
            assertEquals(listOf("dirB"), SlotMods.mapNamesToIds(listOf("Foo"), order))
            assertEquals(listOf("dirA"), SlotMods.mapNamesToIds(listOf("Foo "), order))
        }
        // 交换物理可见状态后结果不变
        val tBVisible = tB.copy(enabled = true)
        val tAHidden = tA.copy(enabled = false)
        assertEquals(listOf("dirB"), SlotMods.mapNamesToIds(listOf("Foo"), listOf(tAHidden, tBVisible)))
    }

    @Test
    fun dirtyPresetStillComputesMissingNamesSoSaveKeepsUninstalledRefs() {
        val mods = listOf(mod("a", "Alpha"), mod("b", "Beta"))
        val st = SlotMods.resolve(
            mods = mods, hasSave = true, saveModNames = listOf("LostMod", "Alpha"),
            savedOrder = listOf("b"), savedEnabled = listOf("b"), presetDirty = true,
        )
        assertEquals(listOf("b"), st.enabledIds)
        assertEquals(listOf("LostMod"), st.missingNames)
    }

    @Test
    fun keepMissingNeverDuplicatesRequestedOrAlreadyKeptNames() {
        val old = listOf("Lost", "A", "Lost")
        val merged = SlotMods.keepMissing(old, listOf("B", "Lost"), setOf("Lost", "A")) { it }
        // requested 已有 B、Lost（不重复插 Lost）；A 作为缺失项在 old 索引 1 处插入一次
        assertEquals(listOf("B", "A", "Lost"), merged)
    }

    @Test
    fun planLaunchModSyncCoversDirectAndMenuLaunchSemantics() {
        val s0 = SlotMods.State(enabledIds = listOf("a"), orderIds = listOf("a", "b"), missingNames = listOf("Lost0"))
        val s1 = SlotMods.State(enabledIds = listOf("b"), orderIds = listOf("b"))
        val s2New = SlotMods.State(enabledIds = listOf("c"), orderIds = listOf("c"))
        val map = mapOf(0 to s0, 1 to s1, 2 to s2New)

        // 直达已建档：只放开目标槽集合，写目标槽并清预设，不标待写
        val directExisting = SlotMods.planLaunchModSync(
            directSlot = 0, existingIndices = listOf(0, 1), slotMap = map, configuredNewSlots = setOf(2),
        )
        assertEquals(setOf("a"), directExisting.visibleIds)
        assertEquals(
            listOf(SlotMods.LaunchModPlan.TargetWrite(0, listOf("a"), listOf("Lost0"))),
            directExisting.diskWrites,
        )
        assertEquals(emptySet<Int>(), directExisting.pendingAfterLaunch)

        // 直达未建档：不写文件、目录只放该预设、标待写
        val directNew = SlotMods.planLaunchModSync(
            directSlot = 2, existingIndices = listOf(0, 1), slotMap = map,
        )
        assertEquals(setOf("c"), directNew.visibleIds)
        assertTrue(directNew.diskWrites.isEmpty())
        assertEquals(setOf(2), directNew.pendingAfterLaunch)

        // 普通菜单启动：放开所有槽位（含空槽预设）并集；把所有已建档正式槽写盘规范化；
        // 只给“用户显式配置过的空槽”保持待写，未配置空槽绝不能被打上全关预设
        val menu = SlotMods.planLaunchModSync(
            directSlot = null, existingIndices = listOf(0, 1), slotMap = map,
            configuredNewSlots = setOf(2),
        )
        assertEquals(setOf("a", "b", "c"), menu.visibleIds)
        assertEquals(listOf(0, 1), menu.diskWrites.map { it.slot })
        assertEquals(setOf(2), menu.pendingAfterLaunch)

        val menuUnconfiguredNew = SlotMods.planLaunchModSync(
            directSlot = null, existingIndices = listOf(0, 1), slotMap = map,
            configuredNewSlots = emptySet(),
        )
        assertEquals(emptySet<Int>(), menuUnconfiguredNew.pendingAfterLaunch)
    }

    @Test
    fun applyToggleAppendsNewAndRemovesCleanly() {
        val cur = listOf("a", "b")
        val order = listOf("b", "c", "a", "d")
        val on = SlotMods.applyToggle(cur, order, listOf("d", "c"), enable = true)
        assertEquals(listOf("a", "b", "c", "d"), on)
        val off = SlotMods.applyToggle(on, order, listOf("b", "c"), enable = false)
        assertEquals(listOf("a", "d"), off)
        assertEquals(listOf("a"), SlotMods.applyToggle(cur, order, listOf("b"), enable = false))
    }

    @Test
    fun stateToggleAppendsInLibraryOrderAndIgnoresUnknownIds() {
        val state = SlotMods.State(
            enabledIds = listOf("b", "a"), orderIds = listOf("b", "a", "d", "e", "c"),
            missingNames = listOf("Lost"),
        )
        val on = state.toggle(listOf("c", "unknown", "b", "d", "c"), enable = true)
        assertEquals(listOf("b", "a", "d", "c"), on.enabledIds)
        assertEquals(listOf("b", "a", "d", "c", "e"), on.orderIds)
        assertEquals(state.missingNames, on.missingNames)

        val off = on.toggle(listOf("b", "d"), enable = false)
        assertEquals(listOf("a", "c"), off.enabledIds)
        assertEquals(listOf("a", "c", "b", "d", "e"), off.orderIds)
        assertEquals(state.missingNames, off.missingNames)
        assertEquals(off, off.toggle(listOf("unknown"), enable = true))
    }

    @Test
    fun stateReorderMovesFilteredModsWithoutChangingHiddenSlotsOrEnabledSet() {
        val state = SlotMods.State(
            enabledIds = listOf("a", "b", "c"), orderIds = listOf("a", "b", "c", "d", "e", "f"),
            missingNames = listOf("Lost"),
        )
        val moved = state.reorder(
            visible = listOf("a", "c", "d", "f"),
            reordered = listOf("c", "a", "f", "d"),
        )
        assertEquals(listOf("c", "b", "a"), moved.enabledIds)
        assertEquals(listOf("c", "b", "a", "f", "e", "d"), moved.orderIds)
        assertEquals(state.missingNames, moved.missingNames)
    }

    @Test
    fun stateReorderKeepsEnabledModsFirstWhenDraggingAcrossDisabledMods() {
        val state = SlotMods.State(enabledIds = listOf("a", "b"), orderIds = listOf("a", "b", "c", "d"))
        val moved = state.reorder(visible = listOf("a", "d"), reordered = listOf("d", "a"))
        assertEquals(listOf("b", "a"), moved.enabledIds)
        assertEquals(listOf("b", "a", "d", "c"), moved.orderIds)
    }

    @Test
    fun stateReorderIgnoresStaleVisibleOrderAndInvalidPermutations() {
        val ids = listOf("a", "b", "c")
        val state = SlotMods.State(enabledIds = ids, orderIds = ids)
        // 拖动期间已发生另一次排序，旧列表即使包含相同的 id 也不能覆盖当前顺序。
        assertEquals(state, state.reorder(listOf("b", "a", "c"), listOf("c", "b", "a")))
        assertEquals(state, state.reorder(ids, listOf("c", "a")))
        assertEquals(state, state.reorder(ids, listOf("c", "b", "b")))
        assertEquals(state, state.reorder(ids, listOf("c", "b", "unknown")))
    }

    @Test
    fun mergeReorderedKeepsHiddenItemsRelativeSlots() {
        val full = listOf("a", "b", "c", "d", "e")
        // 只可见 b, d, e，把可见顺序改成 e, b, d，隐藏的 a、c 位置不动
        val merged = SlotMods.mergeReordered(full, listOf("b", "d", "e"), listOf("e", "b", "d"))
        assertEquals(listOf("a", "e", "c", "b", "d"), merged)
    }

    @Test
    fun existingBloodmoonSaveRequiresCrimsonCourtEvenWhenToggledOff() {
        val selected = GameDlc.selection(listOf("runaway"), existingMode = "bloodmoon")
        assertEquals(listOf("crimson_court", "runaway"), selected)
        assertEquals(selected, GameDlc.toggle(selected, "crimson_court", enable = false, existingMode = "bloodmoon"))
        assertEquals(listOf("crimson_court"), GameDlc.selection(emptyList(), existingMode = "bloodmoon"))
    }

    @Test
    fun newBloodmoonPresetCanDisableCrimsonCourtAndFallBackToBase() {
        val selected = GameDlc.toggle(listOf("crimson_court", "runaway"), "crimson_court", enable = false)
        assertEquals(listOf("runaway"), selected)
        assertEquals("base", GameDlc.sanitizeModeForDlc("bloodmoon", selected))
    }

    @Test
    fun consecutiveDlcTogglesAccumulateInCatalogOrder() {
        val first = GameDlc.toggle(emptyList(), "runaway", enable = true)
        val second = GameDlc.toggle(first, "districts", enable = true)
        assertEquals(listOf("districts", "runaway"), second)
        assertEquals(second, GameDlc.toggle(second, "unknown", enable = true))
        assertEquals(listOf("districts"), GameDlc.toggle(second, "runaway", enable = false))
    }

    @Test
    fun difficultyModesFollowSelectedDlcAndFallbackCleanly() {
        val allModes = GameDlc.availableModes(GameDlc.DEFAULT_IDS).map { it.id }
        assertEquals(listOf("radiant", "base", "new_game_plus", "bloodmoon"), allModes)

        val noCourt = GameDlc.ALL_IDS.filterNot { it == "crimson_court" }
        assertEquals(listOf("radiant", "base", "new_game_plus"), GameDlc.availableModes(noCourt).map { it.id })
        assertEquals("base", GameDlc.sanitizeModeForDlc("bloodmoon", noCourt))
        assertEquals("bloodmoon", GameDlc.sanitizeModeForDlc("bloodmoon", GameDlc.DEFAULT_IDS))
        assertEquals("radiant", GameDlc.sanitizeModeForDlc("radiant", emptyList()))
        assertEquals("bloodmoon", GameDlc.sanitizeModeForDlc("unknown_mode", GameDlc.DEFAULT_IDS).let {
            GameDlc.sanitizeModeForDlc("bloodmoon", GameDlc.DEFAULT_IDS)
        })
        assertEquals("base", GameDlc.sanitizeModeForDlc("unknown_mode", GameDlc.DEFAULT_IDS))
    }

    @Test
    fun fullOrderPutsEnabledFirstThenPreservesDisabledRelativeOrder() {
        val order = SlotMods.fullOrderFrom(
            allIds = listOf("a", "b", "c", "d"),
            previousOrder = listOf("d", "b", "c", "a"),
            enabledOrdered = listOf("c", "a"),
        )
        assertEquals(listOf("c", "a", "d", "b"), order)
    }
}
