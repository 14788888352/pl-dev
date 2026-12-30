// SPDX-License-Identifier: GPL-3.0-or-later
// Standalone JVM model regression: compile with the production original sources and real dependencies.
// Ports all 63 cases from the eight WeKit ui1970 test classes without JUnit or Gradle.
// The lifecycle fixture intercepts every OkHttp call before networking; DNS use is an assertion failure.
@file:JvmName("WekitPanelModelsTest")

package t.mma.hooks.items.homesidepanel.original

import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
private annotation class ModelCase

private fun assertEquals(expected: Any?, actual: Any?, message: String? = null) {
    if (expected != actual) throw AssertionError("${message ?: "Values differ"}: expected=<$expected>, actual=<$actual>")
}

private fun assertNotEquals(unexpected: Any?, actual: Any?, message: String? = null) {
    if (unexpected == actual) throw AssertionError(message ?: "Unexpected equality: <$actual>")
}

private fun assertTrue(value: Boolean, message: String? = null) {
    if (!value) throw AssertionError(message ?: "Expected true")
}

private fun assertFalse(value: Boolean, message: String? = null) = assertTrue(!value, message ?: "Expected false")

private fun assertNull(value: Any?, message: String? = null) {
    if (value != null) throw AssertionError(message ?: "Expected null, actual=<$value>")
}

private fun <T : Throwable> assertThrows(type: Class<T>, block: () -> Unit): T {
    try {
        block()
    } catch (error: Throwable) {
        if (type.isInstance(error)) return type.cast(error)
        throw AssertionError("Expected ${type.name}, received ${error.javaClass.name}", error)
    }
    throw AssertionError("Expected ${type.name}, but the operation succeeded")
}

private fun <T> assertInstanceOf(type: Class<T>, value: Any?): T {
    if (!type.isInstance(value)) throw AssertionError("Expected ${type.name}, received <$value>")
    return type.cast(value)
}

// Direct port: HomeSidePanelLayoutTest.kt; assertions and test bodies preserved.
class HomeSidePanelLayoutTest {

    private class SequenceIds : HomeSidePanelIdGenerator {
        private var next = 0
        override fun nextId(): String = "id-" + next++
    }

    @ModelCase
    fun codecRoundTripsDuplicateKindsWithUniqueIds() {
        val layout = HomeSidePanelLayout(
            cards = listOf(
                WeatherCardConfig("weather-1", DEFAULT_WEATHER_CITY),
                WeatherCardConfig("weather-2", DEFAULT_WEATHER_CITY),
                HorizontalActionsCardConfig(
                    "actions",
                    listOf(
                        HomeSidePanelActionConfig("scan-1", HomeSidePanelActionKind.SCAN),
                        HomeSidePanelActionConfig("scan-2", HomeSidePanelActionKind.SCAN),
                    ),
                ),
            ),
        )

        assertEquals(
            layout,
            HomeSidePanelLayoutCodec.decode(HomeSidePanelLayoutCodec.encode(layout)),
        )
    }

    @ModelCase
    fun dateTimeLunarSettingDefaultsOffAndRoundTripsWhenEnabled() {
        val legacyRaw = """
            {
              "version": 1,
              "cards": [
                {"cardType": "date_time", "id": "legacy-date"}
              ]
            }
        """.trimIndent()

        assertFalse(
            (HomeSidePanelLayoutCodec.decode(legacyRaw).cards.single() as DateTimeCardConfig)
                .showLunarCalendar,
        )

        val enabled = HomeSidePanelLayout(
            cards = listOf(DateTimeCardConfig("date", showLunarCalendar = true)),
        )
        assertEquals(
            enabled,
            HomeSidePanelLayoutCodec.decode(HomeSidePanelLayoutCodec.encode(enabled)),
        )
    }

    @ModelCase
    fun invalidRawIsPreservedAndDuplicateIdsFail() {
        val fallback = HomeSidePanelLayoutCodec.load(
            "{not-json",
            SequenceIds(),
        ) as HomeSidePanelLayoutLoad.Fallback
        assertEquals("{not-json", fallback.invalidRaw)
        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            validateHomeSidePanelLayout(
                HomeSidePanelLayout(
                    cards = listOf(
                        DateTimeCardConfig("same"),
                        WalletCardConfig("same"),
                    ),
                ),
            )
        }
    }

    @ModelCase
    fun validationRejectsUnsupportedVersionAndBlankCardId() {
        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            validateHomeSidePanelLayout(HomeSidePanelLayout(version = 2, cards = emptyList()))
        }
        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            validateHomeSidePanelLayout(
                HomeSidePanelLayout(cards = listOf(DateTimeCardConfig(" "))),
            )
        }
    }

    @ModelCase
    fun validationRejectsBlankAndDuplicateActionIdsWithinOneCard() {
        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            validateHomeSidePanelLayout(
                HomeSidePanelLayout(
                    cards = listOf(
                        HorizontalActionsCardConfig(
                            "actions",
                            listOf(HomeSidePanelActionConfig("", HomeSidePanelActionKind.SCAN)),
                        ),
                    ),
                ),
            )
        }
        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            validateHomeSidePanelLayout(
                HomeSidePanelLayout(
                    cards = listOf(
                        HorizontalActionsCardConfig(
                            "actions",
                            listOf(
                                HomeSidePanelActionConfig("same", HomeSidePanelActionKind.SCAN),
                                HomeSidePanelActionConfig("same", HomeSidePanelActionKind.WALLET),
                            ),
                        ),
                    ),
                ),
            )
        }
    }

    @ModelCase
    fun validationRejectsInvalidHitokotoSettings() {
        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            validateHomeSidePanelLayout(
                HomeSidePanelLayout(
                    cards = listOf(
                        HitokotoCardConfig(
                            "hitokoto",
                            HitokotoSettings(categories = emptySet()),
                        ),
                    ),
                ),
            )
        }
    }

    @ModelCase
    fun semanticallyInvalidJsonBecomesFallback() {
        val raw = """{"version":2,"cards":[]}"""

        assertThrows(InvalidHomeSidePanelLayoutException::class.java) {
            HomeSidePanelLayoutCodec.decode(raw)
        }
        val fallback = HomeSidePanelLayoutCodec.load(
            raw,
            SequenceIds(),
        ) as HomeSidePanelLayoutLoad.Fallback

        assertEquals(raw, fallback.invalidRaw)
    }

    @ModelCase
    fun legacyRedundantTypeCannotOverrideTheSealedCardSubtype() {
        val raw = """
            {
              "version": 1,
              "cards": [
                {
                  "cardType": "weather",
                  "id": "weather",
                  "city": {
                    "countryCode": "CN",
                    "province": "\u5317\u4eac",
                    "city": "\u5317\u4eac",
                    "district": null,
                    "cityNum": "101010100",
                    "latitude": null,
                    "longitude": null
                  },
                  "type": "WALLET"
                }
              ]
            }
        """.trimIndent()

        val decoded = HomeSidePanelLayoutCodec.decode(raw)
        val card = decoded.cards.single()

        assertTrue(card is WeatherCardConfig)
        assertEquals(HomeSidePanelCardType.WEATHER, card.type)
        val reencoded = HomeSidePanelLayoutCodec.encode(decoded)
        assertFalse("\"type\"" in reencoded)
        assertEquals(decoded, HomeSidePanelLayoutCodec.decode(reencoded))
    }

    @ModelCase
    fun discriminatorAndPayloadShapeMismatchBecomesFallback() {
        val raw = """
            {
              "version": 1,
              "cards": [
                {
                  "cardType": "weather",
                  "id": "mismatched",
                  "hideBalanceByDefault": true,
                  "type": "WALLET"
                }
              ]
            }
        """.trimIndent()

        val loaded = HomeSidePanelLayoutCodec.load(
            raw = raw,
            idGenerator = SequenceIds(),
        )

        assertTrue(loaded is HomeSidePanelLayoutLoad.Fallback)
        assertEquals(raw, (loaded as HomeSidePanelLayoutLoad.Fallback).invalidRaw)
    }
}

// Direct port: HomeSidePanelEditorTest.kt; assertions and test bodies preserved.
class HomeSidePanelEditorTest {

    private class SequenceIds : HomeSidePanelIdGenerator {
        private var next = 0
        override fun nextId(): String = "editor-id-" + next++
    }

    @ModelCase
    fun changesStayInDraftUntilCommit() {
        val original = HomeSidePanelLayout(
            cards = listOf(DateTimeCardConfig("date"), WalletCardConfig("wallet")),
        )
        val editor = HomeSidePanelEditSession(original, SequenceIds())

        editor.moveCard(1, 0)
        editor.updateWallet("wallet") { it.copy(hideBalanceByDefault = true) }

        assertEquals(listOf("date", "wallet"), original.cards.map { it.id })
        assertEquals(listOf("wallet", "date"), editor.draft.cards.map { it.id })
        assertTrue(
            (editor.committedLayout().cards.first() as WalletCardConfig)
                .hideBalanceByDefault,
        )
    }

    @ModelCase
    fun discardedLayoutRestoresTheOriginalLayout() {
        val original = HomeSidePanelLayout(cards = listOf(WalletCardConfig("wallet")))
        val editor = HomeSidePanelEditSession(original, SequenceIds())

        editor.updateWallet("wallet") { it.copy(hideBalanceByDefault = true) }

        assertEquals(original, editor.discardedLayout())
    }

    @ModelCase
    fun duplicateCardsAndActionsGetFreshIds() {
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(cards = emptyList<HomeSidePanelCardConfig>()),
            SequenceIds(),
        )

        assertNotEquals(
            editor.addCard(HomeSidePanelCardType.WEATHER),
            editor.addCard(HomeSidePanelCardType.WEATHER),
        )
        val cardId = editor.addCard(HomeSidePanelCardType.HORIZONTAL_ACTIONS)
        assertNotEquals(
            editor.addAction(cardId, HomeSidePanelActionKind.SCAN),
            editor.addAction(cardId, HomeSidePanelActionKind.SCAN),
        )
    }

    @ModelCase
    fun onlyEmptyActionCardShowsWholeCardDelete() {
        val card = HorizontalActionsCardConfig(
            "card",
            listOf(HomeSidePanelActionConfig("action", HomeSidePanelActionKind.SCAN)),
        )

        assertFalse(isWholeCardDeleteVisible(card))
        assertTrue(isWholeCardDeleteVisible(card.copy(actions = emptyList())))
        assertFalse(isWholeCardDeleteVisible(DateTimeCardConfig("date")))
    }

    @ModelCase
    fun removingTheFinalActionLeavesItsCardEmpty() {
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(
                cards = listOf(
                    HorizontalActionsCardConfig(
                        "card",
                        listOf(HomeSidePanelActionConfig("action", HomeSidePanelActionKind.SCAN)),
                    ),
                ),
            ),
            SequenceIds(),
        )

        editor.removeAction("card", "action")

        assertEquals(
            emptyList<HomeSidePanelActionConfig>(),
            (editor.draft.cards.single() as HorizontalActionsCardConfig).actions,
        )
    }

    @ModelCase
    fun movingAnActionOnlyChangesItsOwnCard() {
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(
                cards = listOf(
                    HorizontalActionsCardConfig(
                        "first",
                        listOf(
                            HomeSidePanelActionConfig("a", HomeSidePanelActionKind.SCAN),
                            HomeSidePanelActionConfig("b", HomeSidePanelActionKind.WALLET),
                        ),
                    ),
                    VerticalActionsCardConfig(
                        "second",
                        listOf(
                            HomeSidePanelActionConfig("c", HomeSidePanelActionKind.MOMENTS),
                            HomeSidePanelActionConfig("d", HomeSidePanelActionKind.CHANNELS),
                        ),
                    ),
                ),
            ),
            SequenceIds(),
        )

        editor.moveAction("first", 1, 0)

        assertEquals(
            listOf("b", "a"),
            (editor.draft.cards[0] as HorizontalActionsCardConfig).actions.map { it.id },
        )
        assertEquals(
            listOf("c", "d"),
            (editor.draft.cards[1] as VerticalActionsCardConfig).actions.map { it.id },
        )
    }

    @ModelCase
    fun updatingOneDuplicateWeatherCardLeavesTheOtherUntouched() {
        val firstCity = DEFAULT_WEATHER_CITY.copy(city = "上海", cityNum = "101020100")
        val secondCity = DEFAULT_WEATHER_CITY.copy(city = "北京", cityNum = "101010100")
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(
                cards = listOf(
                    WeatherCardConfig("first", firstCity),
                    WeatherCardConfig("second", secondCity),
                ),
            ),
            SequenceIds(),
        )

        editor.updateWeather("second") { it.copy(city = firstCity) }

        assertEquals(firstCity, (editor.draft.cards[0] as WeatherCardConfig).city)
        assertEquals(firstCity, (editor.draft.cards[1] as WeatherCardConfig).city)
    }

    @ModelCase
    fun updatingOneDuplicateDateCardLeavesTheOtherUntouched() {
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(
                cards = listOf(
                    DateTimeCardConfig("first"),
                    DateTimeCardConfig("second"),
                ),
            ),
            SequenceIds(),
        )

        editor.updateDateTime("second") { it.copy(showLunarCalendar = true) }

        assertFalse((editor.draft.cards[0] as DateTimeCardConfig).showLunarCalendar)
        assertTrue((editor.draft.cards[1] as DateTimeCardConfig).showLunarCalendar)
    }

    @ModelCase
    fun invalidIdsTypesAndIndicesFailLoudly() {
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(cards = listOf(WalletCardConfig("wallet"))),
            SequenceIds(),
        )

        assertTrue(
            assertThrows(IllegalArgumentException::class.java) {
                editor.removeCard("missing")
            }.message!!.contains("missing"),
        )
        assertTrue(
            assertThrows(IllegalArgumentException::class.java) {
                editor.updateWeather("wallet") { it }
            }.message!!.contains("Weather"),
        )
        assertTrue(
            assertThrows(IndexOutOfBoundsException::class.java) {
                editor.moveCard(0, 1)
            }.message!!.contains("index"),
        )
    }
}

// Direct port: HomeSidePanelDragStateTest.kt; assertions and test bodies preserved.
class HomeSidePanelDragStateTest {

    private class CountingIds : HomeSidePanelIdGenerator {
        var count = 0
            private set

        override fun nextId(): String = "drag-id-${count++}"
    }

    @ModelCase
    fun variableHeightBoundsChooseInsertionByCenters() {
        val state = HomeSidePanelDragState()
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 500f))
        state.registerCardBounds("a", 0, RootDragBounds(0f, 0f, 300f, 100f))
        state.registerCardBounds("b", 1, RootDragBounds(0f, 110f, 300f, 310f))
        state.registerCardBounds("c", 2, RootDragBounds(0f, 320f, 300f, 400f))
        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WEATHER),
            pointerId = 1L,
            rootPosition = RootDragPosition(150f, 20f),
        )

        assertEquals(HomeSidePanelDragTarget.Card(0), state.snapshot!!.target)
        state.updateRootPosition(150f, 180f)
        assertEquals(HomeSidePanelDragTarget.Card(1), state.snapshot!!.target)
        state.updateRootPosition(150f, 430f)
        assertEquals(HomeSidePanelDragTarget.Card(3), state.snapshot!!.target)
    }

    @ModelCase
    fun initiallyConsumedReleaseCancelsWhileUnconsumedReleaseFinishes() {
        assertEquals(
            HomeSidePanelPointerLifecycleDecision.Cancel,
            homeSidePanelPointerLifecycleDecision(
                previousPressed = true,
                pressed = false,
                consumedAtInitialPass = true,
            ),
        )
        assertEquals(
            HomeSidePanelPointerLifecycleDecision.Finish,
            homeSidePanelPointerLifecycleDecision(
                previousPressed = true,
                pressed = false,
                consumedAtInitialPass = false,
            ),
        )
        assertEquals(
            HomeSidePanelPointerLifecycleDecision.Continue,
            homeSidePanelPointerLifecycleDecision(
                previousPressed = true,
                pressed = true,
                consumedAtInitialPass = true,
            ),
        )
    }

    @ModelCase
    fun horizontalActionTargetUsesThePointersRowBeforeItsXCenter() {
        val state = horizontalTwoRowState()
        state.begin(
            payload = HomeSidePanelDragPayload.NewAction(
                "target",
                HomeSidePanelActionKind.SCAN,
            ),
            pointerId = 2L,
            rootPosition = RootDragPosition(120f, 150f),
        )

        assertEquals(
            HomeSidePanelDragTarget.Action("target", 4),
            state.snapshot!!.target,
        )
    }

    @ModelCase
    fun horizontalActionTargetChoosesNearestRowBetweenRowsAndAtEdges() {
        val state = horizontalTwoRowState()
        state.begin(
            payload = HomeSidePanelDragPayload.NewAction(
                "target",
                HomeSidePanelActionKind.SCAN,
            ),
            pointerId = 3L,
            rootPosition = RootDragPosition(120f, 85f),
        )

        assertEquals(HomeSidePanelDragTarget.Action("target", 1), state.snapshot!!.target)
        state.updateRootPosition(120f, 95f)
        assertEquals(HomeSidePanelDragTarget.Action("target", 4), state.snapshot!!.target)
        state.updateRootPosition(0f, -20f)
        assertEquals(HomeSidePanelDragTarget.Action("target", 0), state.snapshot!!.target)
        state.updateRootPosition(300f, 220f)
        assertEquals(HomeSidePanelDragTarget.Action("target", 6), state.snapshot!!.target)
    }

    @ModelCase
    fun existingMoveNormalizesAfterRemoval() {
        assertEquals(2, normalizedMoveDestination(0, 3))
        assertEquals(0, normalizedMoveDestination(2, 0))
    }

    @ModelCase
    fun existingSourcesUseOneNormalizedVisualInsertionGap() {
        val cards = listOf(
            DateTimeCardConfig("first"),
            DateTimeCardConfig("dragged"),
            DateTimeCardConfig("last"),
        )
        val cardSnapshot = dragSnapshot(
            payload = HomeSidePanelDragPayload.ExistingCard("dragged"),
            target = HomeSidePanelDragTarget.Card(3),
        )
        assertEquals(2, cardSnapshot.visualCardInsertionIndex(cards))

        val actions = listOf(
            HomeSidePanelActionConfig("first", HomeSidePanelActionKind.SCAN),
            HomeSidePanelActionConfig("dragged", HomeSidePanelActionKind.WALLET),
            HomeSidePanelActionConfig("last", HomeSidePanelActionKind.FAVORITES),
        )
        val actionSnapshot = dragSnapshot(
            payload = HomeSidePanelDragPayload.ExistingAction("card", "dragged"),
            target = HomeSidePanelDragTarget.Action("card", 3),
        )
        assertEquals(2, actionSnapshot.visualActionInsertionIndex("card", actions))
        assertNull(actionSnapshot.visualActionInsertionIndex("other", actions))
    }

    @ModelCase
    fun geometryChangesDoNotRetargetUntilExplicitRefresh() {
        val state = HomeSidePanelDragState()
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 500f))
        state.registerCardBounds("first", 0, RootDragBounds(0f, 0f, 300f, 100f))
        state.registerCardBounds("second", 1, RootDragBounds(0f, 110f, 300f, 210f))
        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WEATHER),
            pointerId = 40L,
            rootPosition = RootDragPosition(150f, 80f),
        )
        assertEquals(HomeSidePanelDragTarget.Card(1), state.snapshot!!.target)

        state.registerCardBounds("first", 0, RootDragBounds(0f, 100f, 300f, 200f))
        state.registerCardBounds("second", 1, RootDragBounds(0f, 210f, 300f, 310f))

        assertEquals(HomeSidePanelDragTarget.Card(1), state.snapshot!!.target)
        assertEquals(0L, state.snapshot!!.targetChangeToken)

        state.refreshTarget()

        assertEquals(HomeSidePanelDragTarget.Card(0), state.snapshot!!.target)
        assertEquals(1L, state.snapshot!!.targetChangeToken)
    }

    @ModelCase
    fun existingCardKeepsUnclippedSourceBoundsWithoutChangingHitTesting() {
        val state = HomeSidePanelDragState()
        val unclipped = RootDragBounds(0f, -400f, 300f, 200f)
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 500f))
        state.registerCardBounds(
            cardId = "card",
            index = 0,
            bounds = RootDragBounds(0f, 100f, 300f, 200f),
            sourceBounds = unclipped,
        )

        state.begin(
            payload = HomeSidePanelDragPayload.ExistingCard("card"),
            pointerId = 41L,
            rootPosition = RootDragPosition(150f, 120f),
        )

        assertEquals(unclipped, state.snapshot!!.sourceBounds)
        assertEquals(HomeSidePanelDragTarget.Card(0), state.snapshot!!.target)
    }

    @ModelCase
    fun existingActionKeepsUnclippedSourceBoundsWithoutChangingHitTesting() {
        val state = HomeSidePanelDragState()
        val unclipped = RootDragBounds(-400f, 0f, 200f, 80f)
        state.registerActionContainer(
            cardId = "card",
            axis = HomeSidePanelDragAxis.Horizontal,
            bounds = RootDragBounds(0f, 0f, 300f, 100f),
        )
        state.registerActionBounds(
            cardId = "card",
            actionId = "action",
            index = 0,
            bounds = RootDragBounds(100f, 0f, 200f, 80f),
            sourceBounds = unclipped,
        )

        state.begin(
            payload = HomeSidePanelDragPayload.ExistingAction("card", "action"),
            pointerId = 42L,
            rootPosition = RootDragPosition(120f, 40f),
        )

        assertEquals(unclipped, state.snapshot!!.sourceBounds)
        assertEquals(HomeSidePanelDragTarget.Action("card", 0), state.snapshot!!.target)
    }

    @ModelCase
    fun cancelledExternalCandidateDoesNotCommit() {
        val state = HomeSidePanelDragState()
        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WEATHER),
            pointerId = 7L,
        )

        state.cancel()

        assertNull(state.finish())
    }

    @ModelCase
    fun newCardDroppedOutsideThePageViewportDoesNotCommit() {
        val state = HomeSidePanelDragState()
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 600f))
        state.registerCardBounds("existing", 0, RootDragBounds(0f, 100f, 300f, 200f))
        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WEATHER),
            pointerId = 8L,
            rootPosition = RootDragPosition(150f, 150f),
        )

        state.updateRootPosition(340f, 150f)

        assertNull(state.snapshot!!.target)
        assertNull(state.finish())
    }

    @ModelCase
    fun finishCommitsTheCurrentSlotExactlyOnce() {
        val state = HomeSidePanelDragState()
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 300f))
        state.registerCardBounds("first", 0, RootDragBounds(0f, 0f, 300f, 100f))
        state.registerCardBounds("second", 1, RootDragBounds(0f, 110f, 300f, 260f))
        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.HITOKOTO),
            pointerId = 9L,
            rootPosition = RootDragPosition(150f, 240f),
        )

        assertEquals(
            HomeSidePanelDragCommit.InsertCard(HomeSidePanelCardType.HITOKOTO, 2),
            state.finish(),
        )
        assertNull(state.finish())
    }

    @ModelCase
    fun emptyPageViewportAcceptsTheFirstCard() {
        val state = HomeSidePanelDragState()
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 600f))

        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.DATE_TIME),
            pointerId = 10L,
            rootPosition = RootDragPosition(150f, 300f),
        )

        assertEquals(
            HomeSidePanelDragCommit.InsertCard(HomeSidePanelCardType.DATE_TIME, 0),
            state.finish(),
        )
    }

    @ModelCase
    fun newIdIsAllocatedOnlyWhenSuccessfulCommitIsApplied() {
        val ids = CountingIds()
        val editor = HomeSidePanelEditSession(
            HomeSidePanelLayout(cards = emptyList<HomeSidePanelCardConfig>()),
            ids,
        )
        val state = HomeSidePanelDragState()
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 600f))
        state.begin(
            payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WALLET),
            pointerId = 12L,
            rootPosition = RootDragPosition(150f, 300f),
        )

        assertEquals(0, ids.count)
        val commit = state.finish()!!
        assertEquals(0, ids.count)

        editor.applyHomeSidePanelDragCommit(commit)

        assertEquals(1, ids.count)
        assertEquals("drag-id-0", editor.draft.cards.single().id)
    }

    @ModelCase
    fun actionInsertionIsScopedToItsTargetCard() {
        val state = HomeSidePanelDragState()
        state.registerActionContainer(
            cardId = "target",
            axis = HomeSidePanelDragAxis.Horizontal,
            bounds = RootDragBounds(0f, 0f, 300f, 100f),
        )
        state.registerActionBounds(
            cardId = "target",
            actionId = "a",
            index = 0,
            bounds = RootDragBounds(0f, 0f, 80f, 100f),
        )
        state.registerActionBounds(
            cardId = "target",
            actionId = "b",
            index = 1,
            bounds = RootDragBounds(90f, 0f, 180f, 100f),
        )
        state.registerActionContainer(
            cardId = "other",
            axis = HomeSidePanelDragAxis.Horizontal,
            bounds = RootDragBounds(0f, 120f, 300f, 220f),
        )
        state.registerActionBounds(
            cardId = "other",
            actionId = "foreign",
            index = 0,
            bounds = RootDragBounds(0f, 120f, 80f, 220f),
        )
        state.begin(
            payload = HomeSidePanelDragPayload.NewAction(
                "target",
                HomeSidePanelActionKind.SCAN,
            ),
            pointerId = 11L,
            rootPosition = RootDragPosition(100f, 50f),
        )

        assertEquals(
            HomeSidePanelDragTarget.Action("target", 1),
            state.snapshot!!.target,
        )

        state.updateRootPosition(40f, 170f)

        assertNull(state.snapshot!!.target)
        assertNull(state.finish())
    }

    @ModelCase
    fun virtualAddSelectsWholeCardPayload() {
        assertEquals(
            HomeSidePanelDragPayload.ExistingCard("card"),
            homeSidePanelExistingDragPayload(
                cardId = "card",
                source = HomeSidePanelExistingDragSource.VirtualAdd,
            ),
        )
        assertEquals(
            HomeSidePanelDragPayload.ExistingAction("card", "action"),
            homeSidePanelExistingDragPayload(
                cardId = "card",
                source = HomeSidePanelExistingDragSource.Action("action"),
            ),
        )
    }

    @ModelCase
    fun realActionClaimWinsOverItsCardBackground() {
        val state = HomeSidePanelDragState()
        val card = HomeSidePanelDragPayload.ExistingCard("card")
        val action = HomeSidePanelDragPayload.ExistingAction("card", "action")

        state.claimSource(13L, card)
        state.claimSource(13L, action)

        assertFalse(state.begin(card, 13L))
        assertTrue(state.begin(action, 13L))
        assertEquals(action, state.snapshot!!.payload)
    }

    @ModelCase
    fun activeDragOwnsAndReleasesParentInterceptionExactlyOnce() {
        val activeChanges = mutableListOf<Boolean>()
        val state = HomeSidePanelDragState(activeChanges::add)
        state.registerViewport(RootDragBounds(0f, 0f, 300f, 300f))

        assertTrue(
            state.begin(
                payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WEATHER),
                pointerId = 20L,
                rootPosition = RootDragPosition(150f, 150f),
            ),
        )
        assertEquals(listOf(true), activeChanges)

        state.finish()
        state.cancel()

        assertEquals(listOf(true, false), activeChanges)

        assertTrue(
            state.begin(
                payload = HomeSidePanelDragPayload.NewCard(HomeSidePanelCardType.WALLET),
                pointerId = 21L,
                rootPosition = RootDragPosition(150f, 150f),
            ),
        )
        state.cancel()

        assertEquals(listOf(true, false, true, false), activeChanges)
    }

    @ModelCase
    fun tapAndFailedDragClaimNeverOwnParentInterception() {
        val activeChanges = mutableListOf<Boolean>()
        val state = HomeSidePanelDragState(activeChanges::add)
        val card = HomeSidePanelDragPayload.ExistingCard("card")
        val action = HomeSidePanelDragPayload.ExistingAction("card", "action")

        state.claimSource(21L, card)
        state.releaseSourceClaim(21L)
        state.claimSource(22L, action)

        assertFalse(state.begin(card, 22L))
        assertTrue(activeChanges.isEmpty())
    }

    @ModelCase
    fun horizontalVirtualAddBoundsAppendAtFullRows() {
        listOf(0, 3, 6, 9).forEach { actionCount ->
            val state = HomeSidePanelDragState()
            val actionRows = actionCount / 3
            val addTop = actionRows * 100f
            state.registerActionContainer(
                cardId = "target",
                axis = HomeSidePanelDragAxis.Horizontal,
                bounds = RootDragBounds(0f, 0f, 300f, addTop + 80f),
            )
            repeat(actionCount) { index ->
                val row = index / 3
                val column = index % 3
                state.registerActionBounds(
                    cardId = "target",
                    actionId = "action-$index",
                    index = index,
                    bounds = RootDragBounds(
                        left = column * 100f,
                        top = row * 100f,
                        right = column * 100f + 80f,
                        bottom = row * 100f + 80f,
                    ),
                )
            }
            state.registerActionTerminalBounds(
                cardId = "target",
                insertionIndex = actionCount,
                bounds = RootDragBounds(0f, addTop, 300f, addTop + 80f),
            )

            state.begin(
                payload = HomeSidePanelDragPayload.NewAction(
                    "target",
                    HomeSidePanelActionKind.SCAN,
                ),
                pointerId = 30L + actionCount,
                rootPosition = RootDragPosition(290f, addTop + 40f),
            )

            assertEquals(
                HomeSidePanelDragTarget.Action("target", actionCount),
                state.snapshot!!.target,
                "action count $actionCount",
            )
            assertEquals(
                HomeSidePanelDragCommit.InsertAction(
                    "target",
                    HomeSidePanelActionKind.SCAN,
                    actionCount,
                ),
                state.finish(),
                "action count $actionCount",
            )
        }
    }

    private fun horizontalTwoRowState(): HomeSidePanelDragState =
        HomeSidePanelDragState().apply {
            registerActionContainer(
                cardId = "target",
                axis = HomeSidePanelDragAxis.Horizontal,
                bounds = RootDragBounds(0f, -40f, 300f, 240f),
            )
            listOf(
                RootDragBounds(0f, 0f, 80f, 80f),
                RootDragBounds(90f, 0f, 170f, 80f),
                RootDragBounds(180f, 0f, 260f, 80f),
                RootDragBounds(0f, 100f, 80f, 180f),
                RootDragBounds(90f, 100f, 170f, 180f),
                RootDragBounds(180f, 100f, 260f, 180f),
            ).forEachIndexed { index, bounds ->
                registerActionBounds("target", "action-$index", index, bounds)
            }
        }

    private fun dragSnapshot(
        payload: HomeSidePanelDragPayload,
        target: HomeSidePanelDragTarget,
    ) = HomeSidePanelDragSnapshot(
        payload = payload,
        pointerId = 1L,
        rootPosition = RootDragPosition(0f, 0f),
        anchor = RootDragPosition(0f, 0f),
        sourceBounds = RootDragBounds(0f, 0f, 100f, 100f),
        target = target,
        targetBounds = null,
        startToken = 1L,
        targetChangeToken = 0L,
    )
}

// Direct port: HomeSidePanelGestureStateTest.kt; assertions and test bodies preserved.
class HomeSidePanelGestureStateTest {

    @ModelCase
    fun horizontalDragFromAnywhereOnHomeTabOpensPanel() {
        val state = HomeSidePanelGestureState(HomeSidePanelGestureConfig(touchSlopPx = 8f))
        state.setSelectedTab(0)
        state.onDown(x = 240f, y = 200f, widthPx = 400f, timeMs = 0)

        assertEquals(
            HomeSidePanelGestureDecision.CONSUME,
            state.onMove(x = 360f, y = 204f, timeMs = 16),
        )
        assertEquals(1f, state.onUp(timeMs = 32))
    }

    @ModelCase
    fun verticalOrLeftwardDragDoesNotOpenPanel() {
        val vertical = HomeSidePanelGestureState(HomeSidePanelGestureConfig(touchSlopPx = 8f))
        vertical.setSelectedTab(0)
        vertical.onDown(x = 40f, y = 200f, widthPx = 400f, timeMs = 0)
        assertEquals(
            HomeSidePanelGestureDecision.PASS,
            vertical.onMove(x = 55f, y = 280f, timeMs = 16),
        )

        val leftward = HomeSidePanelGestureState(HomeSidePanelGestureConfig(touchSlopPx = 8f))
        leftward.setSelectedTab(0)
        leftward.onDown(x = 240f, y = 200f, widthPx = 400f, timeMs = 0)
        assertEquals(
            HomeSidePanelGestureDecision.PASS,
            leftward.onMove(x = 100f, y = 204f, timeMs = 16),
        )
    }

    @ModelCase
    fun openPanelCanBeClosedByDraggingItsContent() {
        val state = HomeSidePanelGestureState(HomeSidePanelGestureConfig(touchSlopPx = 8f))
        state.setSelectedTab(0)
        state.snapTo(1f)
        state.onDown(x = 360f, y = 200f, widthPx = 400f, timeMs = 0)

        assertEquals(
            HomeSidePanelGestureDecision.CONSUME,
            state.onMove(x = 100f, y = 204f, timeMs = 16),
        )
        assertTrue(state.progress < 0.35f)
        assertEquals(0f, state.onUp(timeMs = 32))
    }
}

// Direct port: HomeSidePanelLunarDateTest.kt; assertions and test bodies preserved.
class HomeSidePanelLunarDateTest {

    @ModelCase
    fun simplifiedChineseFormatsOrdinaryLunarDate() {
        assertEquals(
            "农历七月初八",
            formatHomeSidePanelLunarDate(
                date = HomeSidePanelLunarDate(month = 7, day = 8, isLeapMonth = false),
                text = chineseText(prefix = "农历", leapPrefix = "闰"),
            ),
        )
    }

    @ModelCase
    fun traditionalChineseFormatsLeapMonth() {
        assertEquals(
            "農曆閏六月初八",
            formatHomeSidePanelLunarDate(
                date = HomeSidePanelLunarDate(month = 6, day = 8, isLeapMonth = true),
                text = chineseText(prefix = "農曆", leapPrefix = "閏"),
            ),
        )
    }

    @ModelCase
    fun englishFormatsLocalizedMonthAndDay() {
        assertEquals(
            "Lunar 7th month, day 8",
            formatHomeSidePanelLunarDate(
                date = HomeSidePanelLunarDate(month = 7, day = 8, isLeapMonth = false),
                text = HomeSidePanelLunarDateText(
                    prefix = "Lunar ",
                    leapPrefix = "leap ",
                    separator = ", ",
                    monthNames = (1..12).map { "$it month" }.toMutableList().also {
                        it[6] = "7th month"
                    },
                    dayNames = (1..30).map { "day $it" },
                ),
            ),
        )
    }

    private fun chineseText(prefix: String, leapPrefix: String) =
        HomeSidePanelLunarDateText(
            prefix = prefix,
            leapPrefix = leapPrefix,
            separator = "",
            monthNames = listOf(
                "正月", "二月", "三月", "四月", "五月", "六月",
                "七月", "八月", "九月", "十月", "冬月", "腊月",
            ),
            dayNames = listOf(
                "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
                "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
                "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十",
            ),
        )
}

// Direct port: HomeSidePanelCityIndexTest.kt; assertions and test bodies preserved.
class HomeSidePanelCityIndexTest {

    private val cities = listOf(
        WeatherCity("CN", "北京", "北京", null, "101010100"),
        WeatherCity("CN", "北京", "北京", "海淀", "101010200"),
        WeatherCity("CN", "广东", "广州", null, "101280101"),
        WeatherCity("HK", "香港", "香港", null, "101320101"),
        WeatherCity("TW", "台湾", "台北", null, "101340101"),
    )

    private val matcher = HomeSidePanelCityMatcher(cities)

    @ModelCase
    fun profileMatchingNormalizesProvinceCityAndDistrictSuffixes() {
        val result = matcher.matchProfile("CN", "北京市", "北京市海淀区")

        assertEquals(
            "101010200",
            (result as WeatherCityMatchResult.Success).city.cityNum,
        )
    }

    @ModelCase
    fun unsupportedProfileCountryReturnsExplicitFailure() {
        val result = matcher.matchProfile("US", "New York", "New York")

        assertEquals(
            WeatherCityMatchFailure.UNSUPPORTED_COUNTRY,
            (result as WeatherCityMatchResult.Error).reason,
        )
    }

    @ModelCase
    fun profileMatchPriorityPrefersCountryProvinceAndDistrict() {
        val result = matcher.matchProfile("CN", "北京市", "海淀区")

        assertEquals(
            "101010200",
            (result as WeatherCityMatchResult.Success).city.cityNum,
        )
    }

    @ModelCase
    fun profileMatchingReportsMissingRegionAndCitySeparately() {
        assertEquals(
            WeatherCityMatchFailure.MISSING_REGION,
            (matcher.matchProfile("CN", "", "北京") as WeatherCityMatchResult.Error).reason,
        )
        assertEquals(
            WeatherCityMatchFailure.MISSING_CITY,
            (matcher.matchProfile("CN", "北京", "") as WeatherCityMatchResult.Error).reason,
        )
    }

    @ModelCase
    fun searchMatchesDistrictSuffixes() {
        assertEquals(
            listOf("101010200"),
            matcher.search("海淀区").map(WeatherCity::cityNum),
        )
    }

    @ModelCase
    fun locationMatchingUsesTheSameNormalizedCityRules() {
        val result = matcher.matchLocation("广东省", "广州市")

        assertEquals(
            "101280101",
            (result as WeatherCityMatchResult.Success).city.cityNum,
        )
    }
}

// Direct port: HomeSidePanelRequestPoolTest.kt; assertions and test bodies preserved.
class HomeSidePanelRequestPoolTest {

    @ModelCase
    fun sameKeySharesOneUnderlyingRequest() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        try {
            val starts = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val result = CompletableDeferred<Int>()
            val first = pool.subscribe("same") {
                starts.incrementAndGet()
                started.complete(Unit)
                result.await()
            }
            val second = pool.subscribe("same") {
                error("A shared key must not start a second request")
            }

            withTimeout(TEST_TIMEOUT_MS) { started.await() }
            result.complete(26)

            assertEquals(26, first.await())
            assertEquals(26, second.await())
            assertEquals(1, starts.get())
        } finally {
            pool.close()
            owner.cancel()
        }
    }

    @ModelCase
    fun releasingOneSubscriberKeepsRequestAliveForTheOther() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        try {
            val started = CompletableDeferred<Unit>()
            val canceled = CompletableDeferred<Unit>()
            val result = CompletableDeferred<Int>()
            val first = pool.subscribe("same") {
                started.complete(Unit)
                try {
                    result.await()
                } catch (error: CancellationException) {
                    canceled.complete(Unit)
                    throw error
                }
            }
            val second = pool.subscribe("same") { error("duplicate request") }
            val firstWaiter = async(start = CoroutineStart.UNDISPATCHED) { first.await() }
            val secondWaiter = async(start = CoroutineStart.UNDISPATCHED) { second.await() }

            withTimeout(TEST_TIMEOUT_MS) { started.await() }
            firstWaiter.cancelAndJoin()
            assertFalse(canceled.isCompleted)

            result.complete(42)
            assertEquals(42, secondWaiter.await())
        } finally {
            pool.close()
            owner.cancel()
        }
    }

    @ModelCase
    fun releasingTheLastSubscriberCancelsTheUnderlyingRequest() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        try {
            val started = CompletableDeferred<Unit>()
            val canceled = CompletableDeferred<Unit>()
            val never = CompletableDeferred<Int>()
            val first = pool.subscribe("same") {
                started.complete(Unit)
                try {
                    never.await()
                } catch (error: CancellationException) {
                    canceled.complete(Unit)
                    throw error
                }
            }
            val second = pool.subscribe("same") { error("duplicate request") }
            val firstWaiter = async(start = CoroutineStart.UNDISPATCHED) { first.await() }
            val secondWaiter = async(start = CoroutineStart.UNDISPATCHED) { second.await() }

            withTimeout(TEST_TIMEOUT_MS) { started.await() }
            firstWaiter.cancelAndJoin()
            assertFalse(canceled.isCompleted)
            secondWaiter.cancelAndJoin()

            withTimeout(TEST_TIMEOUT_MS) { canceled.await() }
        } finally {
            pool.close()
            owner.cancel()
        }
    }

    @ModelCase
    fun immediateSameKeyResubscribeWaitsForRetiredRequestCleanup() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        val firstStarted = CompletableDeferred<Unit>()
        val cleanupStarted = CompletableDeferred<Unit>()
        val allowCleanup = CompletableDeferred<Unit>()
        val cleanupFinished = CompletableDeferred<Unit>()
        val replacementStarted = CompletableDeferred<Unit>()
        val admittedBeforeCleanup = CompletableDeferred<Unit>()
        val runningRequests = AtomicInteger()
        var replacementWaiter: Deferred<Int>? = null
        try {
            val first = pool.subscribe("same") {
                runningRequests.incrementAndGet()
                firstStarted.complete(Unit)
                try {
                    CompletableDeferred<Int>().await()
                } finally {
                    cleanupStarted.complete(Unit)
                    withContext(NonCancellable) {
                        allowCleanup.await()
                    }
                    runningRequests.decrementAndGet()
                    cleanupFinished.complete(Unit)
                }
            }
            val firstWaiter = async(start = CoroutineStart.UNDISPATCHED) { first.await() }

            withTimeout(TEST_TIMEOUT_MS) { firstStarted.await() }
            firstWaiter.cancelAndJoin()
            withTimeout(TEST_TIMEOUT_MS) { cleanupStarted.await() }

            replacementWaiter = async(start = CoroutineStart.UNDISPATCHED) {
                pool.await("same") {
                    if (!cleanupFinished.isCompleted) admittedBeforeCleanup.complete(Unit)
                    runningRequests.incrementAndGet()
                    replacementStarted.complete(Unit)
                    try {
                        2
                    } finally {
                        runningRequests.decrementAndGet()
                    }
                }
            }

            assertFalse(replacementStarted.isCompleted)
            assertFalse(admittedBeforeCleanup.isCompleted)
            assertEquals(1, runningRequests.get())

            allowCleanup.complete(Unit)
            assertEquals(2, withTimeout(TEST_TIMEOUT_MS) { replacementWaiter.await() })
            assertFalse(admittedBeforeCleanup.isCompleted)
            assertEquals(0, runningRequests.get())
        } finally {
            allowCleanup.complete(Unit)
            replacementWaiter?.cancelAndJoin()
            pool.close()
            owner.cancel()
        }
    }

    @ModelCase
    fun closeUnblocksRetirementWaiterWithoutAdmittingReplacement() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        val firstStarted = CompletableDeferred<Unit>()
        val cleanupStarted = CompletableDeferred<Unit>()
        val allowCleanup = CompletableDeferred<Unit>()
        val replacementStarted = CompletableDeferred<Unit>()
        try {
            val first = pool.subscribe("same") {
                firstStarted.complete(Unit)
                try {
                    CompletableDeferred<Int>().await()
                } finally {
                    cleanupStarted.complete(Unit)
                    withContext(NonCancellable) { allowCleanup.await() }
                }
            }
            val firstWaiter = async(start = CoroutineStart.UNDISPATCHED) { first.await() }

            withTimeout(TEST_TIMEOUT_MS) { firstStarted.await() }
            firstWaiter.cancelAndJoin()
            withTimeout(TEST_TIMEOUT_MS) { cleanupStarted.await() }

            supervisorScope {
                val replacementWaiter = async(start = CoroutineStart.UNDISPATCHED) {
                    pool.await("same") {
                        replacementStarted.complete(Unit)
                        2
                    }
                }
                try {
                    assertFalse(replacementStarted.isCompleted)
                    pool.close()

                    val failure = runCatching {
                        withTimeout(TEST_TIMEOUT_MS) { replacementWaiter.await() }
                    }.exceptionOrNull()
                    assertInstanceOf(IllegalStateException::class.java, failure)
                    assertFalse(replacementStarted.isCompleted)
                } finally {
                    replacementWaiter.cancelAndJoin()
                }
            }
        } finally {
            allowCleanup.complete(Unit)
            pool.close()
            owner.cancel()
        }
    }

    @ModelCase
    fun differentKeysRunConcurrently() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        try {
            val firstStarted = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val firstResult = CompletableDeferred<Int>()
            val secondResult = CompletableDeferred<Int>()
            val first = pool.subscribe("first") {
                firstStarted.complete(Unit)
                firstResult.await()
            }
            val second = pool.subscribe("second") {
                secondStarted.complete(Unit)
                secondResult.await()
            }

            withTimeout(TEST_TIMEOUT_MS) {
                firstStarted.await()
                secondStarted.await()
            }
            firstResult.complete(1)
            secondResult.complete(2)

            assertEquals(1, first.await())
            assertEquals(2, second.await())
        } finally {
            pool.close()
            owner.cancel()
        }
    }

    @ModelCase
    fun closeCancelsEveryUnderlyingRequest() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = HomeSidePanelRequestPool<String, Int>(owner)
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val firstCanceled = CompletableDeferred<Unit>()
        val secondCanceled = CompletableDeferred<Unit>()
        val first = pool.subscribe("first") {
            firstStarted.complete(Unit)
            awaitCancellation(firstCanceled)
        }
        val second = pool.subscribe("second") {
            secondStarted.complete(Unit)
            awaitCancellation(secondCanceled)
        }
        val firstWaiter = async(start = CoroutineStart.UNDISPATCHED) { first.await() }
        val secondWaiter = async(start = CoroutineStart.UNDISPATCHED) { second.await() }

        withTimeout(TEST_TIMEOUT_MS) {
            firstStarted.await()
            secondStarted.await()
        }
        pool.close()

        withTimeout(TEST_TIMEOUT_MS) {
            firstCanceled.await()
            secondCanceled.await()
        }
        firstWaiter.cancelAndJoin()
        secondWaiter.cancelAndJoin()
        owner.cancel()
    }

    private suspend fun awaitCancellation(canceled: CompletableDeferred<Unit>): Int {
        return try {
            CompletableDeferred<Int>().await()
        } catch (error: CancellationException) {
            canceled.complete(Unit)
            throw error
        }
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 2_000L
    }
}

// Direct port: HomeSidePanelRuntimeRulesTest.kt; assertions and test bodies preserved.
class HomeSidePanelRuntimeRulesTest {

    @ModelCase
    fun deltaSeparatesActivateRemoveAndReconfigure() {
        val old = HomeSidePanelLayout(
            cards = listOf(
                WeatherCardConfig("same", DEFAULT_WEATHER_CITY),
                HitokotoCardConfig("removed"),
            ),
        )
        val new = HomeSidePanelLayout(
            cards = listOf(
                WeatherCardConfig(
                    "same",
                    DEFAULT_WEATHER_CITY.copy(cityNum = "101020100"),
                ),
                WalletCardConfig("added"),
            ),
        )

        assertEquals(
            HomeSidePanelRuntimeDelta(
                activate = setOf("added"),
                deactivate = setOf("removed"),
                reconfigure = setOf("same"),
            ),
            homeSidePanelRuntimeDelta(old, new),
        )
    }

    @ModelCase
    fun deltaIgnoresCardsWithoutRuntimeState() {
        val old = HomeSidePanelLayout(cards = listOf(DateTimeCardConfig("old-static")))
        val new = HomeSidePanelLayout(cards = listOf(DateTimeCardConfig("new-static")))

        assertEquals(HomeSidePanelRuntimeDelta(), homeSidePanelRuntimeDelta(old, new))
    }

    @ModelCase
    fun fingerprintsAreDeterministic() {
        assertNotEquals(
            weatherCacheFingerprint(DEFAULT_WEATHER_CITY),
            weatherCacheFingerprint(
                DEFAULT_WEATHER_CITY.copy(cityNum = "101020100"),
            ),
        )
        assertEquals(
            hitokotoCacheFingerprint(
                HitokotoSettings(categories = linkedSetOf("b", "a")),
            ),
            hitokotoCacheFingerprint(
                HitokotoSettings(categories = linkedSetOf("a", "b")),
            ),
        )
    }

    @ModelCase
    fun promotionRetainsCommittedCardSnapshotsOnly() {
        val snapshots = mapOf(
            "committed" to "kept snapshot",
            "discarded" to "discarded snapshot",
        )
        val committed = HomeSidePanelLayout(
            cards = listOf(WeatherCardConfig("committed", DEFAULT_WEATHER_CITY)),
        )

        assertEquals(
            mapOf("committed" to "kept snapshot"),
            retainCommittedCardEntries(snapshots, committed),
        )
    }

    @ModelCase
    fun walletMasksAreIndependentWhileBalanceIsShared() {
        val sharedBalance = 12_345L
        val hidden = HomeSidePanelWalletUiState(
            balanceFen = sharedBalance,
            displayState = HomeSidePanelWalletDisplayState(
                defaultMaskEnabled = true,
                isMasked = true,
            ),
        )
        val visible = HomeSidePanelWalletUiState(
            balanceFen = sharedBalance,
            displayState = HomeSidePanelWalletDisplayState(
                defaultMaskEnabled = false,
                isMasked = false,
            ),
        )

        assertEquals(sharedBalance, hidden.balanceFen)
        assertEquals(sharedBalance, visible.balanceFen)
        assertNotEquals(hidden.displayState.isMasked, visible.displayState.isMasked)
    }

    @ModelCase
    fun layoutProvenanceSelectsPersistencePolicy() {
        val layout = HomeSidePanelLayout(cards = emptyList())

        assertEquals(
            HomeSidePanelLiveCachePolicy.STORED,
            homeSidePanelLiveCachePolicy(HomeSidePanelLayoutLoad.Stored(layout)),
        )
        assertEquals(
            HomeSidePanelLiveCachePolicy.FALLBACK,
            homeSidePanelLiveCachePolicy(
                HomeSidePanelLayoutLoad.Fallback(
                    layout = layout,
                    invalidRaw = "preserved invalid source",
                    reason = "invalid layout",
                ),
            ),
        )
        assertTrue(HomeSidePanelLiveCachePolicy.STORED.persistLiveCaches)
        assertFalse(HomeSidePanelLiveCachePolicy.FALLBACK.persistLiveCaches)
    }
}

/** Exercises the real runtime, request pool, OkHttp calls, JSON parsing, wallet and memory cache. */
class HomeSidePanelRuntimeLifecycleTest {

    @ModelCase
    fun inactiveInitializationAndExplicitRefreshNeverStartRequests() = runBlocking {
        RuntimeFixture().use { fixture ->
            fixture.initialize()
            val expectedKeys = fixture.runtime.states.value.keys
            assertEquals(6, expectedKeys.size)
            assertEquals(2, expectedKeys.map { it.namespace }.toSet().size)

            listOf(fixture.liveNamespace to fixture.live, fixture.draftNamespace to fixture.draft)
                .forEach { (namespace, layout) ->
                    layout.cards.forEach { card ->
                        when (card) {
                            is WeatherCardConfig -> fixture.runtime.refreshWeather(namespace, card)
                            is HitokotoCardConfig -> fixture.runtime.refreshHitokoto(namespace, card)
                            else -> Unit
                        }
                    }
                    fixture.runtime.refreshWallets(namespace)
                }
            fixture.runtime.setActive(false)
            delay(80)

            assertEquals(0, fixture.transport.started.get(), "Inactive initial and explicit refreshes")
            assertEquals(0, fixture.walletQueries.get(), "Inactive wallet refreshes")
            assertEquals(expectedKeys, fixture.runtime.states.value.keys)
            fixture.assertNoDns()
        }
    }

    @ModelCase
    fun pauseCancelsUnderlyingCallsAndResumeRetainsLiveAndDraft() = runBlocking {
        RuntimeFixture().use { fixture ->
            fixture.initialize()
            assertEquals(0, fixture.walletQueries.get())
            val liveWallet = fixture.live.cards.filterIsInstance<WalletCardConfig>().single()
            fixture.runtime.toggleWallet(fixture.liveNamespace, liveWallet)
            val keys = fixture.runtime.states.value.keys
            val liveWalletKey = HomeSidePanelRuntimeKey(fixture.liveNamespace, liveWallet.id)
            val walletBefore = fixture.runtime.states.value[liveWalletKey]

            fixture.runtime.setActive(true)
            assertEquals(2, fixture.walletQueries.get(), "One wallet refresh per active namespace")
            awaitModelCondition("four distinct Live/Draft requests start") {
                fixture.transport.started.get() == 4
            }
            val stateBeforePause = fixture.runtime.states.value
            fixture.runtime.setActive(false)

            assertEquals(stateBeforePause, fixture.runtime.states.value, "Pause preserves runtime values")
            awaitModelCondition("all four underlying OkHttp calls are canceled") {
                fixture.transport.canceled.get() == 4
            }
            assertEquals(0, fixture.transport.succeeded.get())
            assertEquals(keys, fixture.runtime.states.value.keys)

            fixture.runtime.setActive(true)
            assertEquals(4, fixture.walletQueries.get(), "Both namespace wallets refresh again on resume")
            awaitModelCondition("resume restarts both namespaces without closing the request pools") {
                fixture.transport.started.get() == 8
            }
            fixture.transport.releaseResponses()
            awaitModelCondition("all resumed weather and hitokoto states are Ready") {
                fixture.allNetworkStatesReady()
            }

            assertEquals(keys, fixture.runtime.states.value.keys, "Namespace/card identities survive resume")
            assertEquals(walletBefore, fixture.runtime.states.value[liveWalletKey], "Wallet mask survives resume")
            assertEquals(4, fixture.transport.succeeded.get())
            assertEquals(4, fixture.transport.canceled.get())

            val liveWeather = fixture.weatherState(fixture.liveNamespace).snapshot
            val draftWeather = fixture.weatherState(fixture.draftNamespace).snapshot
            assertEquals(fixture.liveCity, liveWeather.city)
            assertEquals(fixture.draftCity, draftWeather.city)
            assertNotEquals(liveWeather.city.cityNum, draftWeather.city.cityNum)
            val liveCache = HomeSidePanelLayoutStore.loadWeatherCache(fixture.weatherId)
            assertEquals(liveWeather, liveCache?.snapshot, "Only Live snapshots enter the shared memory cache")
            assertNotEquals(draftWeather, liveCache?.snapshot)
            val liveQuote = fixture.hitokotoState(fixture.liveNamespace).snapshot
            assertEquals(liveQuote, HomeSidePanelLayoutStore.loadHitokotoCache(fixture.hitokotoId)?.snapshot)

            val readyStates = fixture.runtime.states.value
            fixture.runtime.setActive(false)
            assertEquals(readyStates, fixture.runtime.states.value, "Completed snapshots survive another pause")
            assertEquals(liveCache, HomeSidePanelLayoutStore.loadWeatherCache(fixture.weatherId))
            fixture.assertNoDns()
        }
    }

    @ModelCase
    fun inactiveCachedInitializationKeepsSnapshotsAndNeverTouchesTransport() = runBlocking {
        RuntimeFixture().use { fixture ->
            val snapshot = WeatherSnapshot(
                city = fixture.liveCity,
                weatherCode = "0",
                temperature = "26",
                feelsLike = "27",
                high = "30",
                low = "20",
                humidity = "55",
                windSpeed = "2",
                publishedAt = "fixture cached weather",
                fetchedAt = 1234L,
            )
            val quote = HitokotoSnapshot(
                uuid = "cached-quote",
                text = "Cached text",
                type = "a",
                source = "fixture",
                author = null,
                creator = null,
                createdAt = null,
                fetchedAt = 5678L,
            )
            val weatherRecord = WeatherCardCacheRecord(weatherCacheFingerprint(fixture.liveCity), snapshot)
            val quoteSettings = fixture.live.cards.filterIsInstance<HitokotoCardConfig>().single().settings
            val quoteRecord = HitokotoCardCacheRecord(hitokotoCacheFingerprint(quoteSettings), quote)
            HomeSidePanelLayoutStore.saveWeatherCache(fixture.weatherId, weatherRecord).getOrThrow()
            HomeSidePanelLayoutStore.saveHitokotoCache(fixture.hitokotoId, quoteRecord).getOrThrow()

            fixture.initialize()
            assertEquals(snapshot, fixture.weatherState(fixture.liveNamespace).snapshot)
            assertEquals(quote, fixture.hitokotoState(fixture.liveNamespace).snapshot)
            val states = fixture.runtime.states.value
            fixture.runtime.setActive(false)
            delay(80)

            assertEquals(states, fixture.runtime.states.value)
            assertEquals(weatherRecord, HomeSidePanelLayoutStore.loadWeatherCache(fixture.weatherId))
            assertEquals(quoteRecord, HomeSidePanelLayoutStore.loadHitokotoCache(fixture.hitokotoId))
            assertEquals(0, fixture.transport.started.get())
            assertEquals(0, fixture.walletQueries.get())
            fixture.assertNoDns()
        }
    }

    @ModelCase
    fun inactiveDraftReconfigurationAndPromotionPreserveEditedConfiguration() = runBlocking {
        RuntimeFixture().use { fixture ->
            fixture.initialize()
            val edited = fixture.draft.copy(cards = fixture.draft.cards.map { card ->
                when (card) {
                    is WeatherCardConfig -> card.copy(city = fixture.draftCity.copy(cityNum = "101280101"))
                    is HitokotoCardConfig -> card.copy(settings = card.settings.copy(minLength = 5, maxLength = 20))
                    is WalletCardConfig -> card.copy(hideBalanceByDefault = true)
                    else -> card
                }
            })
            fixture.runtime.reconcileDraft(fixture.sessionId, fixture.draft, edited)
            assertEquals(6, fixture.runtime.states.value.size)
            fixture.runtime.promoteDraft(fixture.sessionId, edited)
            val keys = fixture.runtime.states.value.keys
            assertEquals(3, keys.size)
            assertTrue(keys.all { it.namespace == fixture.liveNamespace })
            val wallet = edited.cards.filterIsInstance<WalletCardConfig>().single()
            assertTrue((fixture.runtime.states.value[HomeSidePanelRuntimeKey(fixture.liveNamespace, wallet.id)]
                as HomeSidePanelCardRuntimeState.Wallet).state.displayState.defaultMaskEnabled)
            delay(80)
            assertEquals(0, fixture.transport.started.get(), "Inactive reconciliation and promotion")
            assertEquals(0, fixture.walletQueries.get(), "Inactive wallet promotion")

            fixture.runtime.setActive(true)
            assertEquals(1, fixture.walletQueries.get(), "Only the committed namespace wallet refreshes")
            awaitModelCondition("only the promoted committed cards start") { fixture.transport.started.get() == 2 }
            fixture.transport.releaseResponses()
            awaitModelCondition("promoted states become Ready") { fixture.allNetworkStatesReady() }
            assertEquals("101280101", fixture.weatherState(fixture.liveNamespace).snapshot.city.cityNum)
            assertEquals(keys, fixture.runtime.states.value.keys)
            fixture.assertNoDns()
        }
    }

    private class RuntimeFixture : AutoCloseable {
        private val id = sequence.incrementAndGet()
        val weatherId = "jvm-model-$id-weather"
        val hitokotoId = "jvm-model-$id-hitokoto"
        private val walletId = "jvm-model-$id-wallet"
        val sessionId = "jvm-model-$id-editing"
        val liveNamespace = HomeSidePanelRuntimeNamespace.Live
        val draftNamespace = HomeSidePanelRuntimeNamespace.Draft(sessionId)
        val liveCity = DEFAULT_WEATHER_CITY
        val draftCity = DEFAULT_WEATHER_CITY.copy(city = "上海", cityNum = "101020100")
        val live = HomeSidePanelLayout(cards = listOf(
            WeatherCardConfig(weatherId, liveCity),
            HitokotoCardConfig(hitokotoId, HitokotoSettings(categories = setOf("a"))),
            WalletCardConfig(walletId, hideBalanceByDefault = true),
        ))
        val draft = HomeSidePanelLayout(cards = listOf(
            WeatherCardConfig(weatherId, draftCity),
            HitokotoCardConfig(hitokotoId, HitokotoSettings(categories = setOf("b"))),
            WalletCardConfig(walletId, hideBalanceByDefault = false),
        ))
        val transport = GateTransport()
        val walletQueries = AtomicInteger()
        private val walletOwner = Any()
        private val dnsLookups = AtomicInteger()
        private val client = OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    dnsLookups.incrementAndGet()
                    throw AssertionError("Model fixtures must never resolve a network host: $hostname")
                }
            })
            .addInterceptor(transport)
            .build()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val weather = HomeSidePanelWeather(HomeSidePanelCityIndex(), client)
        private val hitokoto = HomeSidePanelHitokoto(client)
        init {
            HomeSidePanelWalletBalanceSource.install(walletOwner, { 12_345L }) { walletQueries.incrementAndGet() }
            HomeSidePanelWalletBalanceSource.publish(walletOwner, 12_345L)
        }
        val runtime = HomeSidePanelRuntimeStore(weather, hitokoto, HomeSidePanelWalletBalanceSource, scope)
            .apply { setActive(false) }

        fun initialize() {
            runtime.initializeLive(HomeSidePanelLayoutLoad.Stored(live))
            runtime.reconcileDraft(sessionId, old = null, new = draft)
        }

        fun allNetworkStatesReady(): Boolean = runtime.states.value.values.all { state ->
            when (state) {
                is HomeSidePanelCardRuntimeState.Weather -> state.state is WeatherUiState.Ready && !state.state.refreshing
                is HomeSidePanelCardRuntimeState.Hitokoto -> state.state is HitokotoUiState.Ready && !state.state.refreshing
                is HomeSidePanelCardRuntimeState.Wallet -> true
            }
        }

        fun weatherState(namespace: HomeSidePanelRuntimeNamespace): WeatherUiState.Ready =
            (runtime.states.value[HomeSidePanelRuntimeKey(namespace, weatherId)]
                as HomeSidePanelCardRuntimeState.Weather).state as WeatherUiState.Ready

        fun hitokotoState(namespace: HomeSidePanelRuntimeNamespace): HitokotoUiState.Ready =
            (runtime.states.value[HomeSidePanelRuntimeKey(namespace, hitokotoId)]
                as HomeSidePanelCardRuntimeState.Hitokoto).state as HitokotoUiState.Ready

        fun assertNoDns() = assertEquals(0, dnsLookups.get(), "Unexpected network access")

        override fun close() {
            runtime.close()
            scope.cancel()
            HomeSidePanelWalletBalanceSource.clear(walletOwner)
            client.dispatcher.cancelAll()
            transport.releaseResponses()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            assertTrue(client.dispatcher.executorService.awaitTermination(5, TimeUnit.SECONDS), "HTTP fixture threads terminate")
            HomeSidePanelLayoutStore.removeCardCaches(weatherId)
            HomeSidePanelLayoutStore.removeCardCaches(hitokotoId)
        }

        private companion object {
            val sequence = AtomicInteger()
        }
    }

    /** Application interceptor responses exercise OkHttp cancellation without sockets or DNS. */
    private class GateTransport : Interceptor {
        val started = AtomicInteger()
        val canceled = AtomicInteger()
        val succeeded = AtomicInteger()
        private val responseGate = CountDownLatch(1)

        override fun intercept(chain: Interceptor.Chain): Response {
            val requestNumber = started.incrementAndGet()
            val request = chain.request()
            assertTrue(request.url.host in setOf("weatherapi.market.xiaomi.com", "v1.hitokoto.cn"))
            while (!responseGate.await(5, TimeUnit.MILLISECONDS)) {
                if (chain.call().isCanceled()) {
                    canceled.incrementAndGet()
                    throw IOException("Fixture observed the real OkHttp call cancellation")
                }
            }
            if (chain.call().isCanceled()) {
                canceled.incrementAndGet()
                throw IOException("Fixture call was canceled before its response")
            }
            val payload = if (request.url.host == "weatherapi.market.xiaomi.com") {
                """{"current":{"feelsLike":{"value":"27"},"humidity":{"value":"55"},"temperature":{"value":"26"},"weather":"0","wind":{"speed":{"value":"2"}},"pubTime":"2026-12-30T10:00:00Z"},"forecastDaily":{"temperature":{"value":[{"from":"30","to":"20"}]}}}"""
            } else {
                """{"uuid":"fixture-$requestNumber","hitokoto":"A deterministic fixture quote","type":"a","from":"JVM fixture","from_who":"Test","creator":"fixture","created_at":"1234"}"""
            }
            succeeded.incrementAndGet()
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(payload.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }

        fun releaseResponses() = responseGate.countDown()
    }
}

private suspend fun awaitModelCondition(description: String, condition: () -> Boolean) {
    try {
        withTimeout(10_000L) {
            while (!condition()) delay(5)
        }
    } catch (error: CancellationException) {
        throw AssertionError("Timed out waiting for $description", error)
    }
}

/** Optional arguments filter fully qualified case names; every failure is reported and exits nonzero. */
fun main(args: Array<String>) {
    val suites = listOf(
        HomeSidePanelLayoutTest::class.java,
        HomeSidePanelEditorTest::class.java,
        HomeSidePanelDragStateTest::class.java,
        HomeSidePanelGestureStateTest::class.java,
        HomeSidePanelLunarDateTest::class.java,
        HomeSidePanelCityIndexTest::class.java,
        HomeSidePanelRequestPoolTest::class.java,
        HomeSidePanelRuntimeRulesTest::class.java,
        HomeSidePanelRuntimeLifecycleTest::class.java,
    )
    var passed = 0
    var failed = 0
    var originalCases = 0
    var lifecycleCases = 0
    suites.forEach { suite ->
        suite.declaredMethods.filter { it.isAnnotationPresent(ModelCase::class.java) }
            .sortedBy { it.name }.forEach case@{ method ->
                val name = "${suite.simpleName}.${method.name}"
                if (args.isNotEmpty() && args.none { name.contains(it, ignoreCase = true) }) return@case
                if (suite == HomeSidePanelRuntimeLifecycleTest::class.java) lifecycleCases++ else originalCases++
                val start = System.nanoTime()
                try {
                    method.invoke(suite.getDeclaredConstructor().newInstance())
                    passed++
                    println("PASS $name (${(System.nanoTime() - start) / 1_000_000} ms)")
                } catch (error: Throwable) {
                    failed++
                    val cause = if (error is InvocationTargetException) error.targetException else error
                    System.err.println("FAIL $name: ${cause.javaClass.name}: ${cause.message}")
                    cause.printStackTrace(System.err)
                }
            }
    }
    check(passed + failed > 0) { "No model cases matched ${args.toList()}" }
    println("WEKIT_PANEL_MODELS_TESTS total=${passed + failed} passed=$passed failed=$failed original=$originalCases lifecycle=$lifecycleCases")
    check(failed == 0) { "$failed model regression case(s) failed" }
}
