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

    private fun localRefs(vararg names: String) = names.map { ModRef(it, MOD_LOCAL_SOURCE) }

    @Test
    fun existingSaveUsesPersistGameOrderNotOtherSlotOrDiskHiddenState() {
        val mods = listOf(mod("a", "Alpha"), mod("b", "Beta"), mod("c", "Gamma"), mod("d", "Delta"))
        val st = SlotMods.Library(mods).resolve(
            hasSave = true,
            saveModRefs = localRefs("Gamma", "Alpha"), // 存档里只启用了这两个，顺序是 Gamma 在前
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
        val preset = SlotMods.Library(mods).resolve(
            hasSave = true, saveModRefs = localRefs("Alpha"),
            savedOrder = listOf("b", "a"), savedEnabled = listOf("b", "a"), presetDirty = true,
            defaultNewEnabledIds = listOf("a"),
        )
        assertEquals(listOf("b", "a"), preset.enabledIds)

        // 落盘后 presetDirty 清 false，回到以存档内容为准
        val after = SlotMods.Library(mods).resolve(
            hasSave = true, saveModRefs = localRefs("Beta", "Alpha"),
            savedOrder = listOf("b", "a"), savedEnabled = listOf("b", "a"), presetDirty = false,
            defaultNewEnabledIds = listOf("a"),
        )
        assertEquals(preset.enabledIds, after.enabledIds)
    }

    @Test
    fun newSaveWithoutExplicitConfigUsesDefaultAndExplicitEmptyMeansAllOff() {
        val mods = listOf(mod("a"), mod("b"), mod("c", enabled = false))
        val fresh = SlotMods.Library(mods).resolve(
            hasSave = false, saveModRefs = emptyList(),
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
            defaultNewEnabledIds = listOf("a", "b"),
        )
        assertEquals(listOf("a", "b"), fresh.enabledIds)

        val explicitOff = SlotMods.Library(mods).resolve(
            hasSave = false, saveModRefs = emptyList(),
            savedOrder = emptyList(), savedEnabled = emptyList(), presetDirty = true,
            defaultNewEnabledIds = listOf("a", "b"),
        )
        assertEquals(emptyList<String>(), explicitOff.enabledIds)
    }

    @Test
    fun newSlotWithoutPresetDoesNotInheritPhysicallyEnabledMods() {
        val state = SlotMods.Library(listOf(mod("a"), mod("b", enabled = false), mod("c"))).resolve(
            hasSave = false, saveModRefs = emptyList(),
            savedOrder = listOf("c", "a"), savedEnabled = null, presetDirty = false,
        )
        assertEquals(emptyList<String>(), state.enabledIds)
        assertEquals(listOf("c", "a", "b"), state.orderIds)
    }

    @Test
    fun newSlotDeduplicatesPresetIdsAndReportsUninstalledMods() {
        val state = SlotMods.Library(listOf(mod("a"), mod("b"), mod("c", enabled = false))).resolve(
            hasSave = false, saveModRefs = emptyList(),
            savedOrder = listOf("gone", "a", "b", "c"),
            savedEnabled = listOf("c", "gone", "a", "c"), presetDirty = false,
        )
        assertEquals(listOf("c", "a"), state.enabledIds)
        assertEquals(listOf("c", "a", "b"), state.orderIds)
        assertTrue(state.missingRefs.isEmpty())
        assertTrue(state.issue.orEmpty().contains("gone"))
    }

    @Test
    fun existingSaveKeepsMissingRefsInSaveOrderAndIgnoresCleanPreset() {
        val state = SlotMods.Library(listOf(mod("a", "Alpha"), mod("b", "Beta"), mod("c", "Gamma"))).resolve(
            hasSave = true, saveModRefs = localRefs("Lost Z", "Gamma", "Lost A", "Alpha"),
            savedOrder = listOf("a", "b", "c"), savedEnabled = listOf("b"), presetDirty = false,
        )
        assertEquals(listOf("c", "a"), state.enabledIds)
        assertEquals(listOf("c", "a", "b"), state.orderIds)
        assertEquals(localRefs("Lost Z", "Lost A"), state.missingRefs)
    }

    @Test
    fun resolveMatchesExactTitleOnlyWithoutFolderOrTrimFallback() {
        val mods = listOf(mod("dirA", "Title A"), mod("dirB", "Title B"), mod("emptyTitle", ""))
        val state = SlotMods.Library(mods).resolve(
            hasSave = true,
            saveModRefs = localRefs("Title B", "Title A", "Title B", "missing_mod", "dirA", "emptyTitle", "Title A "),
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
        )
        // 目录名 id、空 Title 的目录名兜底、带尾空格不匹配 Title 的字符串都不会误映射
        assertEquals(listOf("dirB", "dirA"), state.enabledIds)
        assertEquals(localRefs("missing_mod", "dirA", "emptyTitle", "Title A "), state.missingRefs)
    }

    @Test
    fun trimCollisionMappingIsDeterministicAndIndependentOfPhysicalVisibilityOrder() {
        val tA = mod("dirA", "Foo ", enabled = true)
        val tB = mod("dirB", "Foo", enabled = false)
        val swapped = listOf(tA.copy(enabled = false), tB.copy(enabled = true))
        for (order in listOf(listOf(tA, tB), listOf(tB, tA), swapped)) {
            val library = SlotMods.Library(order)
            for ((title, id) in listOf("Foo" to "dirB", "Foo " to "dirA")) {
                val state = library.resolve(
                    hasSave = true, saveModRefs = localRefs(title),
                    savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
                )
                assertEquals(listOf(id), state.enabledIds)
                assertNull(state.issue)
            }
        }
    }

    @Test
    fun ambiguousLocalTitleNeedsExactlyOneSavedIdEvenWhenOneCopyIsHidden() {
        val first = mod("first", "Shared")
        val second = mod("second", "Shared")
        val hidden = second.copy(enabled = false, dir = File("/mods/${ModRepo.DISABLED_PREFIX}second"))
        for (mods in listOf(listOf(first, second), listOf(first, hidden), listOf(hidden, first))) {
            val library = SlotMods.Library(mods)
            assertTrue(library.hasDuplicateTitle(first))
            fun resolve(saved: List<String>?) = library.resolve(
                hasSave = true, saveModRefs = localRefs("Shared"),
                savedOrder = listOf("first", "second"), savedEnabled = saved, presetDirty = false,
            )
            for (saved in listOf(null, listOf("first", "second"))) {
                val ambiguous = resolve(saved)
                assertTrue(ambiguous.issue.orEmpty().contains("Shared"))
                assertTrue(ambiguous.enabledIds.isEmpty())
                assertTrue(ambiguous.missingRefs.isEmpty())
                assertThrows(IllegalStateException::class.java) { library.selection(ambiguous) }
            }
            val selected = resolve(listOf("second"))
            assertNull(selected.issue)
            assertEquals(listOf("second"), selected.enabledIds)
            assertEquals(listOf(mods.single { it.id == "second" }), library.selection(selected))
        }
    }

    @Test
    fun numericSteamRefRequiresWorkshopIdEvenWhenLocalTitleMatches() {
        val local = mod("local", "123456")
        val steam = ModRef("123456", "Steam")
        fun resolve(mods: List<ModInfo>) = SlotMods.Library(mods).resolve(
            hasSave = true, saveModRefs = listOf(steam),
            savedOrder = emptyList(), savedEnabled = listOf("local"), presetDirty = false,
        )
        val missing = resolve(listOf(local))
        assertTrue(missing.enabledIds.isEmpty())
        assertEquals(listOf(steam), missing.missingRefs)
        assertNull(missing.issue)

        val workshop = mod("workshop", "Other Title").copy(workshopId = "123456")
        val installed = resolve(listOf(local, workshop))
        assertEquals(listOf("workshop"), installed.enabledIds)
        assertTrue(installed.missingRefs.isEmpty())
    }

    @Test
    fun dirtyPresetStillComputesMissingRefsSoSaveKeepsUninstalledRefs() {
        val mods = listOf(mod("a", "Alpha"), mod("b", "Beta"))
        val st = SlotMods.Library(mods).resolve(
            hasSave = true, saveModRefs = localRefs("LostMod", "Alpha"),
            savedOrder = listOf("b"), savedEnabled = listOf("b"), presetDirty = true,
        )
        assertEquals(listOf("b"), st.enabledIds)
        assertEquals(localRefs("LostMod"), st.missingRefs)
    }

    @Test
    fun keepMissingNeverDuplicatesRequestedOrAlreadyKeptRefs() {
        val old = localRefs("Lost", "A", "Lost", "A")
        val merged = SlotMods.keepMissing(old, localRefs("B", "Lost"), localRefs("Lost", "A"))
        // requested 已有 B、Lost（不重复插 Lost）；A 作为缺失项在 old 索引 1 处插入一次
        assertEquals(localRefs("B", "A", "Lost"), merged)
    }

    @Test
    fun planLaunchModSyncCoversDirectAndMenuLaunchSemantics() {
        val s0 = SlotMods.State(enabledIds = listOf("a"), orderIds = listOf("a", "b"), missingRefs = localRefs("Lost0"))
        val s1 = SlotMods.State(enabledIds = listOf("b"), orderIds = listOf("b"))
        val s2New = SlotMods.State(enabledIds = listOf("c"), orderIds = listOf("c"))
        val map = mapOf(0 to s0, 1 to s1, 2 to s2New)

        // 直达已建档：只放开目标槽集合，写目标槽并清预设，不标待写
        val directExisting = SlotMods.planLaunchModSync(
            directSlot = 0, existingIndices = listOf(0, 1), slotMap = map, configuredNewSlots = setOf(2),
        )
        assertEquals(setOf("a"), directExisting.visibleIds)
        assertEquals(listOf(0), directExisting.diskWrites)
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
        assertEquals(listOf(0, 1), menu.diskWrites)
        assertEquals(setOf(2), menu.pendingAfterLaunch)

        val menuUnconfiguredNew = SlotMods.planLaunchModSync(
            directSlot = null, existingIndices = listOf(0, 1), slotMap = map,
            configuredNewSlots = emptySet(),
        )
        assertEquals(emptySet<Int>(), menuUnconfiguredNew.pendingAfterLaunch)
    }

    @Test
    fun unresolvedPendingIdBlocksMenuAndDirectLaunchForTheAffectedSlot() {
        val library = SlotMods.Library(listOf(mod("a")))
        val other = SlotMods.State(enabledIds = listOf("a"), orderIds = listOf("a"))
        for (hasSave in listOf(false, true)) {
            val pending = library.resolve(
                hasSave = hasSave, saveModRefs = emptyList(), savedOrder = emptyList(),
                savedEnabled = listOf("a", "gone"), presetDirty = true,
            )
            assertEquals(listOf("a"), pending.enabledIds)
            assertTrue(pending.issue.orEmpty().contains("gone"))
            val slots = mapOf(0 to other, 1 to pending)
            val existing = if (hasSave) listOf(0, 1) else listOf(0)
            for (direct in listOf(null, 1)) {
                val error = assertThrows(IllegalStateException::class.java) {
                    SlotMods.planLaunchModSync(direct, existing, slots, configuredNewSlots = setOf(1))
                }
                assertTrue(error.message.orEmpty().contains("gone"))
            }
            assertEquals(listOf(0), SlotMods.planLaunchModSync(0, existing, slots).diskWrites)
        }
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
            missingRefs = localRefs("Lost"),
        )
        val on = state.toggle(listOf("c", "unknown", "b", "d", "c"), enable = true)
        assertEquals(listOf("b", "a", "d", "c"), on.enabledIds)
        assertEquals(listOf("b", "a", "d", "c", "e"), on.orderIds)
        assertEquals(state.missingRefs, on.missingRefs)

        val off = on.toggle(listOf("b", "d"), enable = false)
        assertEquals(listOf("a", "c"), off.enabledIds)
        assertEquals(listOf("a", "c", "b", "d", "e"), off.orderIds)
        assertEquals(state.missingRefs, off.missingRefs)
        assertEquals(off, off.toggle(listOf("unknown"), enable = true))
    }

    @Test
    fun stateReorderMovesFilteredModsWithoutChangingHiddenSlotsOrEnabledSet() {
        val state = SlotMods.State(
            enabledIds = listOf("a", "b", "c"), orderIds = listOf("a", "b", "c", "d", "e", "f"),
            missingRefs = localRefs("Lost"),
        )
        val moved = state.reorder(
            visible = listOf("a", "c", "d", "f"),
            reordered = listOf("c", "a", "f", "d"),
        )
        assertEquals(listOf("c", "b", "a"), moved.enabledIds)
        assertEquals(listOf("c", "b", "a", "f", "e", "d"), moved.orderIds)
        assertEquals(state.missingRefs, moved.missingRefs)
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
