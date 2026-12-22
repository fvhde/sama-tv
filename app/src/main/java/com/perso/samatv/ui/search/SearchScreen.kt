package com.perso.samatv.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.perso.samatv.Services
import com.perso.samatv.data.AnimeCard
import com.perso.samatv.data.AnimeSamaRepository
import com.perso.samatv.ui.components.Logo
import com.perso.samatv.ui.components.MediaCard
import com.perso.samatv.ui.components.SamaIcon
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.leaveWithDpad
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.theme.TextSecondary
import com.perso.samatv.ui.theme.Accent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
class SearchViewModel(private val repo: AnimeSamaRepository) : ViewModel() {

    data class UiState(
        val query: String = "",
        val items: List<AnimeCard> = emptyList(),
        val page: Int = 0,
        val hasNext: Boolean = false,
        val loading: Boolean = true,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val queries = MutableStateFlow("")
    private var pageJob: Job? = null

    init {
        viewModelScope.launch {
            queries.debounce(400).distinctUntilChanged().collectLatest { query ->
                pageJob?.cancel()
                _state.update { it.copy(items = emptyList(), page = 0, hasNext = false, error = null) }
                fetch(query, 1)
            }
        }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        queries.value = query.trim()
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || !s.hasNext || pageJob?.isActive == true) return
        pageJob = viewModelScope.launch { fetch(queries.value, s.page + 1) }
    }

    private suspend fun fetch(query: String, page: Int) {
        _state.update { it.copy(loading = true) }
        try {
            val result = repo.catalogue(query, page)
            _state.update { s ->
                s.copy(
                    items = (s.items + result.items).distinctBy { it.slug },
                    page = page,
                    hasNext = result.hasNext && result.items.isNotEmpty(),
                    loading = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.message ?: "Erreur réseau") }
        }
    }
}

@Composable
fun SearchScreen(onOpenDetails: (String) -> Unit) {
    val vm: SearchViewModel = viewModel { SearchViewModel(Services.repo) }
    val state by vm.state.collectAsStateWithLifecycle()
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }

    Column(Modifier.fillMaxSize().padding(top = 20.dp)) {
        Row(Modifier.padding(horizontal = ScreenPadding), verticalAlignment = Alignment.CenterVertically) {
            Logo()
            Spacer(Modifier.width(28.dp))
            SearchField(
                value = state.query,
                onValueChange = vm::setQuery,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(fieldFocus),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            if (state.query.isBlank()) "Tout le catalogue" else "Résultats pour « ${state.query.trim()} »",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )
        when {
            state.error != null && state.items.isEmpty() ->
                Text(state.error.orEmpty(), color = Accent, modifier = Modifier.padding(horizontal = ScreenPadding))
            !state.loading && state.items.isEmpty() ->
                Text("Aucun résultat.", color = TextSecondary, modifier = Modifier.padding(horizontal = ScreenPadding))
        }
        LazyVerticalGrid(
            // 4 across a TV, 2 on a phone upright, more on a tablet.
            columns = GridCells.Adaptive(minSize = 170.dp),
            contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(state.items) { card ->
                MediaCard(
                    title = card.title,
                    imageUrl = card.imageUrl,
                    badges = card.langs,
                    onClick = { onOpenDetails(card.slug) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.hasNext || state.loading) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    LaunchedEffect(state.items.size) { vm.loadMore() }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner() }
                }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(50)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.titleMedium.copy(color = Color.White),
        cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        modifier = modifier
            .leaveWithDpad()
            .onFocusChanged { focused = it.isFocused }
            .background(Color.White.copy(alpha = if (focused) 0.16f else 0.08f), shape)
            .border(2.dp, if (focused) Accent else Color.Transparent, shape)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        decorationBox = { inner ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                SamaIcon(Icons.Filled.Search, TextSecondary)
                Spacer(Modifier.width(12.dp))
                Box {
                    if (value.isEmpty()) {
                        Text("Titre, genre…", style = MaterialTheme.typography.titleMedium, color = TextSecondary)
                    }
                    inner()
                }
            }
        },
    )
}
