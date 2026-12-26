package dev.dylanakp.abysstvlauncher.ui.viewmodels

import dev.dylanakp.abysstvlauncher.data.JellyfinRepository
import dev.dylanakp.abysstvlauncher.data.LauncherPreferences
import dev.dylanakp.abysstvlauncher.data.SeerRepository
import dev.dylanakp.abysstvlauncher.data.TmdbRepository
import dev.dylanakp.abysstvlauncher.model.MediaCategory
import dev.dylanakp.abysstvlauncher.model.MediaItem
import dev.dylanakp.abysstvlauncher.ui.LauncherUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class LauncherSearchDelegate(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<LauncherUiState>,
    private val getPrefs: () -> LauncherPreferences?,
    private val jellyfinRepository: JellyfinRepository,
    private val seerRepository: SeerRepository
) {
    private var searchJob: Job? = null

    fun updateSearchQuery(query: String) {
        val q = query.trim()
        searchJob?.cancel()
        if (q.isBlank()) {
            uiState.update { it.copy(searchQuery = query, searchResults = emptyList(), isSearching = false) }
            return
        }

        uiState.update { it.copy(searchQuery = query, isSearching = true) }

        searchJob = scope.launch(Dispatchers.IO) {
            try {
                delay(350L)
                val snapshot = uiState.value
                val jfConfig = snapshot.jellyfinConfig
                val seerConfig = snapshot.seerConfig

                val (jfRemoteResults, seerResults) = coroutineScope {
                    val jfDeferred = async {
                        if (jfConfig.isConfigured) {
                            runCatching { jellyfinRepository.search(jfConfig, q) }.getOrDefault(emptyList())
                        } else emptyList()
                    }
                    val seerDeferred = async {
                        if (seerConfig.isConnected) {
                            runCatching { seerRepository.search(seerConfig, q) }.getOrDefault(emptyList())
                        } else emptyList()
                    }
                    Pair(jfDeferred.await(), seerDeferred.await())
                }

                val qClean = TmdbRepository.cleanTitleForMatching(q)
                val qLower = q.lowercase()
                fun matchesLocal(item: MediaItem): Boolean {
                    if (item.title.lowercase().contains(qLower)) return true
                    return qClean.isNotBlank() && TmdbRepository.cleanTitleForMatching(item.title).contains(qClean)
                }

                val matchedMov = if (jfRemoteResults.isEmpty()) {
                    snapshot.movies.filter(::matchesLocal)
                } else emptyList()
                val matchedSer = if (jfRemoteResults.isEmpty()) {
                    snapshot.series.filter(::matchesLocal)
                } else emptyList()

                val combined = mergeAndDedupeSearchResults(
                    jfResults = jfRemoteResults + matchedMov + matchedSer,
                    seerResults = seerResults,
                    libraryMovies = snapshot.movies,
                    librarySeries = snapshot.series
                )

                uiState.update { state ->
                    if (state.searchQuery.trim() == q) {
                        state.copy(searchResults = combined, isSearching = false)
                    } else state
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                uiState.update { state ->
                    if (state.searchQuery.trim() == q && state.isSearching) {
                        state.copy(isSearching = false)
                    } else state
                }
            }
        }
    }

    fun commitSearchQuery(query: String) {
        val q = query.trim()
        if (q.isBlank()) return
        val current = uiState.value.searchHistory.toMutableList()
        current.remove(q)
        current.add(0, q)
        val trimmed = current.take(15)
        getPrefs()?.searchHistory = trimmed
        uiState.update { it.copy(searchHistory = trimmed) }
    }

    fun clearSearchHistory() {
        getPrefs()?.searchHistory = emptyList()
        uiState.update { it.copy(searchHistory = emptyList()) }
    }

    fun removeSearchHistoryItem(item: String) {
        val current = uiState.value.searchHistory.toMutableList()
        current.remove(item)
        getPrefs()?.searchHistory = current
        uiState.update { it.copy(searchHistory = current) }
    }

    companion object {
        internal fun mergeAndDedupeSearchResults(
            jfResults: List<MediaItem>,
            seerResults: List<MediaItem>,
            libraryMovies: List<MediaItem>,
            librarySeries: List<MediaItem>
        ): List<MediaItem> {
            val out = LinkedHashMap<String, MediaItem>()
            val ownedTmdbKeys = HashSet<Pair<MediaCategory, Int>>()
            val ownedTitleKeys = HashSet<Triple<MediaCategory, String, String>>()

            fun recordOwned(item: MediaItem) {
                out.putIfAbsent(item.id, item)
                item.tmdbId?.let { ownedTmdbKeys.add(item.category to it) }
                val clean = TmdbRepository.cleanTitleForMatching(item.title)
                if (clean.isNotBlank()) {
                    ownedTitleKeys.add(Triple(item.category, clean, item.year))
                }
            }

            jfResults.forEach(::recordOwned)

            val moviesIndex = TmdbRepository.PoolIndex(libraryMovies)
            val seriesIndex = TmdbRepository.PoolIndex(librarySeries)

            for (seerItem in seerResults) {
                val tmdbKey = seerItem.tmdbId?.let { seerItem.category to it }
                if (tmdbKey != null && tmdbKey in ownedTmdbKeys) continue

                val clean = TmdbRepository.cleanTitleForMatching(seerItem.title)
                if (clean.isNotBlank() && Triple(seerItem.category, clean, seerItem.year) in ownedTitleKeys) continue

                // If owned in local Jellyfin library (e.g. different localized title), surface the playable Jellyfin item once
                val libraryMatch = when (seerItem.category) {
                    MediaCategory.MOVIE -> moviesIndex.findMatch(seerItem)
                    MediaCategory.SERIES -> seriesIndex.findMatch(seerItem)
                    else -> null
                }
                if (libraryMatch != null) {
                    recordOwned(libraryMatch)
                    continue
                }

                out.putIfAbsent(seerItem.id, seerItem)
            }

            return out.values.toList()
        }
    }
}
