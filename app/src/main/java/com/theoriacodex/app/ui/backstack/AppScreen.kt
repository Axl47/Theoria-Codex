package com.theoriacodex.app.ui.backstack

import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.app.ui.navigation.TriageMode
import com.theoriacodex.app.ui.navigation.TriageRequest
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

private object SourceKeySerializer : KSerializer<SourceKey> {
    override val descriptor = PrimitiveSerialDescriptor("SourceKey", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: SourceKey) = encoder.encodeString(value.id)
    override fun deserialize(decoder: Decoder): SourceKey = SourceKey.parseOrThrow(decoder.decodeString())
}

@Serializable
internal sealed interface AppScreen {
    @Serializable
    @SerialName("home")
    data object Home : AppScreen

    @Serializable
    @SerialName("search")
    data class BranchSearch(val query: String? = null, val title: String? = null) : AppScreen

    @Serializable
    @SerialName("creator")
    data object CreatorProfile : AppScreen

    @Serializable
    @SerialName("viewer")
    data object Viewer : AppScreen

    @Serializable
    @SerialName("codex")
    data class CodexDetail(val codexId: String) : AppScreen

    @Serializable
    @SerialName("library-search")
    data class LibrarySearch(val profileId: String) : AppScreen

    @Serializable
    @SerialName("settings")
    data object Settings : AppScreen

    @Serializable
    @SerialName("extensions")
    data class Extensions(
        val page: ExtensionsSubpage? = null,
        val addRepo: String? = null,
        val extension: String? = null,
    ) : AppScreen

    @Serializable
    @SerialName("series")
    data class Series(
        @Serializable(with = SourceKeySerializer::class) val source: SourceKey,
        val address: String,
        val entry: String? = null,
        val sharedEntry: String? = null,
        val sharedNumber: Float? = null,
        val sharedPage: Int? = null,
        val sharedAt: Long? = null,
        val linked: Boolean = false,
        val linkWeb: String? = null,
    ) : AppScreen {
        constructor(id: SeriesId, entry: String? = null, shared: SharedEntryFocus? = null, link: SeriesPageLink? = null) : this(
            id.source, id.address, entry, shared?.entryAddress, shared?.entryNumber, shared?.page, shared?.positionSeconds,
            linked = link != null, linkWeb = link?.webUrl,
        )

        val id get() = SeriesId(source, address)
        val sharedFocus get() = SharedEntryFocus(sharedEntry, sharedNumber, sharedPage, sharedAt).takeIf { it.hasTarget }
        val link get() = if (linked) SeriesPageLink(linkWeb) else null
    }

    @Serializable
    @SerialName("series-results")
    data class SeriesSourceResults(
        @Serializable(with = SourceKeySerializer::class) val source: SourceKey,
        val genre: String? = null,
        val search: String = "",
    ) : AppScreen

    @Serializable
    @SerialName("triage")
    data class Triage(val source: ViewerStreamSource, val feedKey: String, val removesAlsoIn: Set<String>? = null) : AppScreen {
        constructor(request: TriageRequest) : this(request.source, request.feedKey, (request.mode as? TriageMode.RemoveFromCodex)?.alsoIn)

        val request get() = TriageRequest(source, feedKey, removesAlsoIn?.let(TriageMode::RemoveFromCodex) ?: TriageMode.Browse)
    }
}
