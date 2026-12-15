package com.infinitycode.ui.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPickerLogicTest {

    private fun m(
        providerId: String,
        providerName: String = providerId,
        modelId: String,
        modelName: String = modelId,
        contextWindow: Long? = 200_000,
        isFree: Boolean = false,
        isDefault: Boolean = false,
        description: String = "",
        status: String? = null,
    ) = ModelPickerEntry(
        providerId = providerId,
        providerName = providerName,
        modelId = modelId,
        modelName = modelName,
        contextWindow = contextWindow,
        isFree = isFree,
        isDefault = isDefault,
        description = description,
        status = status,
    )

    private fun build(
        models: List<ModelPickerEntry>,
        selected: ModelPickerEntry? = null,
        remembered: String = "",
        hiddenProviders: Set<String> = emptySet(),
        hiddenModels: Set<String> = emptySet(),
        query: String = "",
        freeOnly: Boolean = false,
    ) = ModelPickerLogic.build(
        models = models,
        selectedProviderId = selected?.providerId,
        selectedModelId = selected?.modelId,
        rememberedProviderId = remembered,
        hiddenProviderIds = hiddenProviders,
        hiddenModelIds = hiddenModels,
        query = query,
        freeOnly = freeOnly,
    )

    @Test
    fun groupingKeepsProviderOrderAndAssignsModelsToRightGroup() {
        val models = listOf(
            m("zeta", "Zeta", "z1"),
            m("alpha", "Alpha", "a1"),
            m("zeta", "Zeta", "z2"),
        )
        val view = build(models)
        assertEquals(listOf("zeta", "alpha"), view.groups.map { it.providerId })
        assertEquals(listOf("z1", "z2"), view.groups[0].models.map { it.modelId })
        assertEquals(listOf("a1"), view.groups[1].models.map { it.modelId })
    }

    @Test
    fun chipsHiddenForOneProviderShownForTwoWithAllFirstAndCounts() {
        val one = listOf(m("alpha", modelId = "a1"), m("alpha", modelId = "a2"))
        assertTrue(build(one).chips.isEmpty())

        val two = one + listOf(m("beta", modelId = "b1"))
        val view = build(two)
        assertEquals(3, view.chips.size)
        assertEquals("", view.chips.first().providerId)
        assertEquals(3, view.chips.first().count)
        assertEquals(listOf("alpha", "beta"), view.chips.drop(1).map { it.providerId })
        assertEquals(listOf(2, 1), view.chips.drop(1).map { it.count })
    }

    @Test
    fun rememberedProviderMissingOrHiddenFallsBackToAll() {
        val models = listOf(m("alpha", modelId = "a1"), m("beta", modelId = "b1"))
        assertEquals("", build(models, remembered = "gone").activeProviderId)
        assertEquals("", build(models, remembered = "beta", hiddenProviders = setOf("beta")).activeProviderId)
        assertEquals("beta", build(models, remembered = "beta").activeProviderId)
    }

    @Test
    fun searchMatchesNameIdAndDescriptionCaseInsensitivelyAndRespectsChip() {
        val a = m("alpha", "Alpha", "a1", "Fast Model", description = "great for coding")
        val b = m("beta", "Beta", "b1", "Other Model", description = "image editing")
        val models = listOf(a, b)

        assertEquals(listOf("a1"), build(models, query = "FAST").filteredModels.map { it.modelId })
        assertEquals(listOf("a1"), build(models, query = "a1").filteredModels.map { it.modelId })
        assertEquals(listOf("b1"), build(models, query = "image").filteredModels.map { it.modelId })
        // Chip restricts the search scope.
        assertEquals(emptyList<String>(), build(models, query = "other", remembered = "alpha").filteredModels.map { it.modelId })
    }

    @Test
    fun searchFieldHiddenAtEightAndShownAtNine() {
        val eight = (1..8).map { m("alpha", modelId = "m$it") }
        assertFalse(build(eight).showSearch)
        val nine = (1..9).map { m("alpha", modelId = "m$it") }
        assertTrue(build(nine).showSearch)
    }

    @Test
    fun contextFormatting() {
        assertEquals("200K", ModelPickerLogic.formatContext(200_000))
        assertEquals("262K", ModelPickerLogic.formatContext(262_144))
        assertEquals("1048K", ModelPickerLogic.formatContext(1_048_576))
        assertEquals(null, ModelPickerLogic.formatContext(null))
    }

    @Test
    fun hiddenProvidersAndModelsNeverAppear() {
        val models = listOf(
            m("alpha", modelId = "a1"),
            m("alpha", modelId = "a2"),
            m("beta", modelId = "b1"),
        )
        val view = build(models, hiddenProviders = setOf("beta"), hiddenModels = setOf("a2"))
        assertEquals(listOf("a1"), view.visibleModels.map { it.modelId })
        assertEquals(2, view.hiddenCount)
    }

    @Test
    fun selectedModelIsFlaggedAndItsProviderChipMarked() {
        val a = m("alpha", modelId = "a1", isDefault = true)
        val b = m("beta", modelId = "b1")
        val view = build(listOf(a, b), selected = b)
        val betaChip = view.chips.first { it.providerId == "beta" }
        assertTrue(betaChip.containsSelection)
        assertFalse(view.chips.first { it.providerId == "alpha" }.containsSelection)
        assertTrue(ModelPickerLogic.subtitleParts(a).isDefault)
        assertEquals("200K", ModelPickerLogic.subtitleParts(a).contextK)
    }

    @Test
    fun refreshFailureKeepsOldListAndExposesError() {
        val models = listOf(m("alpha", modelId = "a1"))
        val state = ModelPickerUiState(models = models, isRefreshing = true)
        val failed = state.afterRefreshFailure("Network unreachable")
        assertEquals(models, failed.models)
        assertEquals("Network unreachable", failed.errorText)
        assertFalse(failed.isRefreshing)
    }
}