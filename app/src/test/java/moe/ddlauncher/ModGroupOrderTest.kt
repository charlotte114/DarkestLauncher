package moe.ddlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModGroupOrderTest {

    private fun mod(id: String, title: String = id): ModInfo = ModInfo(
        dir = File("/mods/$id"),
        title = title,
        version = "",
        workshopId = "",
        language = "",
        tags = emptyList(),
        description = "",
        iconFile = null,
        enabled = true,
        prepared = true,
        fileCount = 0,
        sizeBytes = 0L,
        modified = 0L,
        notes = emptyList(),
        logicalName = id,
    )

    private fun group(id: String, name: String) = ModGroup(id, name)

    private fun resolve(
        mods: List<ModInfo>,
        hasSave: Boolean,
        saveModNames: List<String>,
        savedOrder: List<String>,
        savedEnabled: List<String>?,
        presetDirty: Boolean,
        defaultNewEnabledIds: List<String> = emptyList(),
        defaultNewOrderIds: List<String> = emptyList(),
        newSaveManualOrder: Boolean = false,
    ): SlotMods.State = SlotMods.Library(mods).resolve(
        hasSave = hasSave,
        saveModRefs = saveModNames.map { ModRef(it, MOD_LOCAL_SOURCE) },
        savedOrder = savedOrder,
        savedEnabled = savedEnabled,
        presetDirty = presetDirty,
        defaultNewEnabledIds = defaultNewEnabledIds,
        defaultNewOrderIds = defaultNewOrderIds,
        newSaveManualOrder = newSaveManualOrder,
    )

    @Test
    fun cleanStateEnforcesSingleGroupPerModAndDropsOrphanAssignments() {
        val groups = listOf(group("g1", "核心"), group("g2", "辅助"))
        val rawAssign = mapOf("a" to "g2", "b" to "g1", "orphan" to "missing-group")
        val assign = ModGroups.cleanAssign(rawAssign, groups)
        assertEquals(mapOf("a" to "g2", "b" to "g1"), assign)

        val rawOrder = mapOf(
            "g1" to listOf("a", "b", "b"),
            "g2" to listOf("a", "b", "c"),
            "missing-group" to listOf("x"),
            "" to listOf("d", "a", "e"),
        )
        val order = ModGroups.cleanOrder(rawOrder, assign, groups)
        assertEquals(listOf("b"), order["g1"])
        assertEquals(listOf("a"), order["g2"])
        assertEquals(listOf("d", "e"), order[""])
        assertFalse(order.containsKey("missing-group"))

        val flat = order.values.flatten()
        assertEquals(flat.size, flat.toSet().size)
    }

    @Test
    fun arrangeListsEveryGroupInOrderWithUngroupedAlwaysLast() {
        val snap = ModGroups.Snapshot(
            groups = listOf(group("g2", "第二"), group("g1", "第一"), group("g3", "空组")),
            assign = mapOf("a" to "g2", "b" to "g1"),
            order = mapOf("g1" to listOf("b")),
        )
        val mods = listOf(mod("a"), mod("b"), mod("u1"))
        val sections = snap.arrange(mods)
        assertEquals(listOf("g2", "g1", "g3", ""), sections.map { it.id })
        assertNull(sections.last().group)
        assertEquals(listOf("a"), sections[0].mods.map { it.id })
        assertEquals(listOf("b"), sections[1].mods.map { it.id })
        assertTrue(sections[2].mods.isEmpty())
        assertEquals(listOf("u1"), sections.last().mods.map { it.id })
        assertEquals(listOf("a", "b", "u1"), snap.libraryOrderIds(mods))

        val allAssigned = ModGroups.Snapshot(
            groups = listOf(group("g1", "核心")),
            assign = mapOf("a" to "g1"),
            order = mapOf("g1" to listOf("a")),
        )
        val s2 = allAssigned.arrange(listOf(mod("a")))
        assertEquals(2, s2.size)
        assertEquals("g1", s2.first().id)
        assertNull(s2.last().group)
        assertTrue(s2.last().mods.isEmpty())
    }

    private fun libGroups(): List<ModGroup> = listOf(group("g2", "功能"), group("g1", "美化"))

    private fun libSnap(groups: List<ModGroup> = libGroups()): ModGroups.Snapshot = ModGroups.Snapshot(
        groups,
        mapOf("b1" to "g2", "b2" to "g2", "a1" to "g1", "a2" to "g1"),
        mapOf("g2" to listOf("b2", "b1"), "g1" to listOf("a2", "a1"), "" to listOf("u2", "u1")),
    )

    private fun sixMods(): List<ModInfo> =
        listOf(mod("u1"), mod("a1"), mod("b1"), mod("u2"), mod("a2"), mod("b2"))

    @Test
    fun newSaveDefaultsToLibraryGroupOrderAndToggleKeepsItStable() {
        val mods = sixMods()
        val libOrder = libSnap().libraryOrderIds(mods)
        assertEquals(listOf("b2", "b1", "a2", "a1", "u2", "u1"), libOrder)

        val initial = resolve(mods, false, emptyList(), emptyList(), null, false, emptyList(), libOrder)
        assertEquals(libOrder, initial.orderIds)
        assertTrue(initial.enabledIds.isEmpty())

        val s1 = initial.toggle(listOf("u1"), true)
        val s2 = s1.toggle(listOf("a1"), true)
        val s3 = s2.toggle(listOf("b2"), true)
        assertEquals(libOrder, s3.orderIds)
        assertEquals(listOf("b2", "a1", "u1"), s3.enabledIds)

        val restored = resolve(mods, false, emptyList(), s3.orderIds, s3.enabledIds, false, emptyList(), libOrder)
        assertEquals(listOf("b2", "a1", "u1"), restored.enabledIds)
        assertEquals(libOrder, restored.orderIds)
        assertEquals(s3.enabledIds, restored.orderIds.filter { it in s3.enabledIds.toSet() })
    }

    @Test
    fun existingSaveOrderUnchangedAndLibraryGroupReorderChangesNewSaveDefault() {
        val mods = sixMods()
        val snap = libSnap()
        val existing = resolve(mods, true, listOf("u1", "a1"), listOf("b2", "u1"), null, false, emptyList(), snap.libraryOrderIds(mods))
        assertEquals(listOf("u1", "a1"), existing.enabledIds)
        assertEquals(listOf("u1", "a1"), existing.orderIds.take(2))
        assertFalse(existing.groupOrdered)

        val swapped = snap.copy(groups = listOf(snap.groups[1], snap.groups[0]))
        val libOrder = swapped.libraryOrderIds(mods)
        assertEquals(listOf("a2", "a1", "b2", "b1", "u2", "u1"), libOrder)
        val st = resolve(mods, false, emptyList(), emptyList(), null, false, emptyList(), libOrder)
        assertEquals(libOrder, st.orderIds)
    }

    @Test
    fun newSaveManualReorderChangesPriorityOrderAndSurvivesLaterToggle() {
        val mods = sixMods()
        val libOrder = libSnap().libraryOrderIds(mods)
        val initial = resolve(mods, false, emptyList(), emptyList(), null, false, emptyList(), libOrder)
        val enabled = initial.toggle(listOf("b2", "a1", "u1"), true)
        assertEquals(listOf("b2", "a1", "u1"), enabled.enabledIds)

        // 在排序模式里把 u1 提到最前：enabledIds = [u1, b2, a1]
        val moved = enabled.reorder(listOf("b2", "a1", "u1"), listOf("u1", "b2", "a1"))
        assertEquals(listOf("u1", "b2", "a1"), moved.enabledIds)
        // 再开关别的 mod 时仍保持手动相对顺序，且全部落在 orderIds 中
        val later = moved.toggle(listOf("b1"), true)
        assertEquals("u1", later.enabledIds.first())
        assertEquals(later.enabledIds, later.orderIds.filter { it in later.enabledIds.toSet() })

        // 建档前再次读回草稿：enabledIds 与 orderIds 过滤后的顺序一致，native 写入与预设落盘顺序相同
        val again = resolve(mods, false, emptyList(), later.orderIds, later.enabledIds, false, emptyList(), libOrder)
        assertEquals(again.enabledIds, again.orderIds.filter { it in again.enabledIds.toSet() })
    }

    @Test
    fun orphanAssignmentFallsBackToLastUngroupedSection() {
        val snap = ModGroups.Snapshot(
            groups = listOf(group("g1", "唯一分组")),
            assign = mapOf("a" to "missing-group"),
            order = mapOf("g1" to listOf("a"), "" to listOf("a")),
        )
        assertEquals("", snap.groupOf("a"))
        val sections = snap.arrange(listOf(mod("a"), mod("b")))
        assertEquals(2, sections.size)
        assertEquals("g1", sections.first().id)
        assertTrue(sections.first().mods.isEmpty())
        assertNull(sections.last().group)
        assertEquals(listOf("a", "b"), sections.last().mods.map { it.id })
    }


    @Test
    fun toggledNewSaveStillTracksLibraryGroupReorderUntilManuallySorted() {
        val mods = sixMods()
        val libOrder = libSnap().libraryOrderIds(mods)
        // 先开关一个 mod，slotOrder 已存了旧库顺序
        val toggled = resolve(mods, false, emptyList(), emptyList(), null, false, emptyList(), libOrder)
            .toggle(listOf("u1"), true)
        // 库分组调序后：未手动排序的新档忽略旧 slotOrder，采用新库顺序，但保留已启用选择
        val newLibOrder = listOf("a2", "a1", "b2", "b1", "u2", "u1")
        val followed = resolve(mods, false, emptyList(), toggled.orderIds, toggled.enabledIds, false, emptyList(), newLibOrder, false)
        assertEquals(newLibOrder, followed.orderIds)
        assertEquals(listOf("u1"), followed.enabledIds)

        // 用户在该新档手动排序后，改库分组顺序不再覆盖该槽位的手动顺序
        val manualSaved = followed.copy(orderIds = listOf("u1", "b2", "a1", "b1", "a2", "u2"), enabledIds = listOf("u1"))
        val kept = resolve(mods, false, emptyList(), manualSaved.orderIds, manualSaved.enabledIds, false, emptyList(), newLibOrder, true)
        assertEquals(manualSaved.orderIds, kept.orderIds)
        assertEquals(listOf("u1"), kept.enabledIds)
    }
}
