package com.homestock.ui.screens.categories

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.ui.components.AppTopBar
import com.homestock.ui.components.EmptyState
import com.homestock.ui.components.ObjetResultCard

@Composable
fun CategoryDetailScreen(
    onBack: () -> Unit,
    onObjet: (Long) -> Unit,
    /** « Ajouter un objet », offered while the category is empty. */
    onAdd: () -> Unit = {},
    viewModel: CategoryDetailViewModel = hiltViewModel(),
) {
    val objets by viewModel.objets.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            AppTopBar(title = viewModel.categorie, onBack = onBack)
        },
    ) { padding ->
        val list = objets
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(padding)) {}
            list.isEmpty() -> EmptyCategory(
                onAdd = onAdd,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(list) { item ->
                    ObjetResultCard(
                        nom = item.objet.nom,
                        categorie = item.objet.categorie,
                        zoneNom = item.zoneNom,
                        emplacementNom = item.emplacementNom,
                        photoUrl = viewModel.photoUrl(item.objet.photoUrl),
                        quantite = item.objet.quantite,
                        unite = item.objet.unite,
                        etat = item.objet.etat,
                        dateExpiration = item.objet.dateExpiration,
                        emplacementPhotoUrl = viewModel.photoUrl(item.emplacementPhotoUrl),
                        zoneSite = item.zoneSite,
                        onClick = { onObjet(item.objet.localId) },
                    )
                }
            }
        }
    }
}

/** Nothing in this category yet: what will show here, and « Ajouter un objet ». */
@Composable
private fun EmptyCategory(onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        EmptyState(
            icon = Icons.Filled.Category,
            title = "Aucun objet dans cette catégorie",
            message = "Les objets ajoutés avec cette catégorie apparaîtront ici.",
        ) {
            Button(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Ajouter un objet")
            }
        }
    }
}
