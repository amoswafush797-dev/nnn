package com.b5g.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.b5g.data.B5gRepository
import com.b5g.model.B5gScreen
import com.b5g.model.OfferCategory
import com.b5g.model.OfferItem
import com.b5g.model.OfferSignature
import com.b5g.ui.components.OfferSignatureCard
import com.b5g.ui.theme.*

private val OfferCategoryTabs = listOf(
  Triple(OfferCategory.ALL, "All", 0.65f),
  Triple(OfferCategory.DATA, "Data", 0.80f),
  Triple(OfferCategory.MINUTES, "Minutes", 1.25f),
  Triple(OfferCategory.SMS, "SMS", 0.72f),
  Triple(OfferCategory.TUNUKIWA, "Tunukiwa", 1.45f)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gOffersScreen(
  onBack: () -> Unit,
  onNavigate: (B5gScreen) -> Unit
) {
  val context = LocalContext.current
  val offers by B5gRepository.mergedOffers.collectAsState()
  val settings by B5gRepository.settings.collectAsState()
  var selectedCategory by remember { mutableStateOf(OfferCategory.ALL) }
  var showFabMenu by remember { mutableStateOf(false) }
  var searchQuery by remember { mutableStateOf("") }
  var isSearching by remember { mutableStateOf(false) }

  var selectedOfferForView by remember { mutableStateOf<OfferItem?>(null) }
  var selectedOfferForDelete by remember { mutableStateOf<OfferItem?>(null) }

  val debouncedSearchQuery by produceState(initialValue = searchQuery, key1 = searchQuery) {
    if (searchQuery.isEmpty()) {
      value = ""
    } else {
      kotlinx.coroutines.delay(120L)
      value = searchQuery
    }
  }
  val disabledOfferIdsSet = remember(settings.disabledOfferIds) {
    settings.disabledOfferIds.toHashSet()
  }
  val filteredOffers = remember(offers, selectedCategory, debouncedSearchQuery) {
    offers.filter { offer ->
      val matchesCategory = selectedCategory == OfferCategory.ALL || offer.category == selectedCategory
      val matchesSearch = debouncedSearchQuery.isBlank() || offer.name.contains(debouncedSearchQuery, ignoreCase = true)
      matchesCategory && matchesSearch
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          if (isSearching) {
            TextField(
              value = searchQuery,
              onValueChange = { searchQuery = it },
              placeholder = { Text("Search offers...", color = TextSecondary) },
              singleLine = true,
              colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                cursorColor = PrimaryGreen
              ),
              modifier = Modifier.fillMaxWidth()
            )
          } else {
            Text("Offers", color = TextPrimary)
          }
        },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = { isSearching = !isSearching; if (!isSearching) searchQuery = "" },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(if (isSearching) Icons.Default.Close else Icons.Default.Search, contentDescription = "Search", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    floatingActionButton = {
      Box(contentAlignment = Alignment.BottomEnd) {
        AnimatedVisibility(
          visible = showFabMenu,
          enter = fadeIn(),
          exit = fadeOut()
        ) {
          Column(
            modifier = Modifier.padding(bottom = 80.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            listOf(
              Triple("Data", PrimaryGreen, OfferCategory.DATA),
              Triple("Minutes", StatusBlue, OfferCategory.MINUTES),
              Triple("Sms", StatusPurple, OfferCategory.SMS),
              Triple("Tunukiwa", StatusAmber, OfferCategory.TUNUKIWA)
            ).forEach { (label, color, category) ->
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.clickable {
                  showFabMenu = false
                  onNavigate(B5gScreen.AddOffer(null, category))
                }
              ) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = DarkSurfaceVariant,
                  shadowElevation = 4.dp
                ) {
                  Text(
                    text = label,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary
                  )
                }
                FloatingActionButton(
                  onClick = {
                    showFabMenu = false
                    onNavigate(B5gScreen.AddOffer(null, category))
                  },
                  containerColor = color,
                  contentColor = DarkBackground,
                  modifier = Modifier.size(48.dp)
                ) {
                  Icon(
                    when (label) {
                      "Data" -> Icons.Default.SwapVert
                      "Minutes" -> Icons.Default.Call
                      "Sms" -> Icons.AutoMirrored.Filled.Message
                      else -> Icons.Default.Star
                    },
                    contentDescription = label,
                    modifier = Modifier.size(20.dp)
                  )
                }
              }
            }
          }
        }

        FloatingActionButton(
          onClick = { showFabMenu = !showFabMenu },
          containerColor = PrimaryGreen,
          contentColor = DarkBackground,
          modifier = Modifier
            .size(56.dp)
            .testTag("b5g_add_offer_fab")
        ) {
          Icon(
            if (showFabMenu) Icons.Default.Close else Icons.Default.Add,
            contentDescription = "Add Offer",
            modifier = Modifier.size(28.dp)
          )
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        OfferCategoryTabs.forEach { (cat, label, tabWeight) ->
          val isSelected = selectedCategory == cat
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (isSelected) PrimaryGreen else DarkSurface,
            modifier = Modifier
              .weight(tabWeight)
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { selectedCategory = cat }
              .testTag("b5g_offer_tab_${cat.name.lowercase()}")
          ) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(vertical = 10.dp, horizontal = 2.dp),
              contentAlignment = Alignment.Center
            ) {
              Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (isSelected) DarkBackground else TextSecondary,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center
              )
            }
          }
        }
      }

      if (filteredOffers.isEmpty()) {
        Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = Alignment.Center
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(24.dp)
          ) {
            Icon(Icons.Default.LocalOffer, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(36.dp))
            Text("No offers yet", style = MaterialTheme.typography.titleMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
            Text(
              "Tap + to add an offer or connect to Host to sync all packages automatically.",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary,
              textAlign = TextAlign.Center
            )
          }
        }
      } else {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.fillMaxSize()
        ) {
          items(
            items = filteredOffers,
            key = { it.id },
            contentType = { "offer_card" }
          ) { offer ->
            val isOfferEnabled = offer.id !in disabledOfferIdsSet
            val (catIcon, catColor, catLabel) = when (offer.category) {
              OfferCategory.DATA -> Triple(Icons.Default.SwapVert, PrimaryGreen, "Data")
              OfferCategory.MINUTES -> Triple(Icons.Default.Call, StatusBlue, "Minutes")
              OfferCategory.SMS -> Triple(Icons.AutoMirrored.Filled.Message, StatusPurple, "SMS")
              OfferCategory.TUNUKIWA -> Triple(Icons.Default.Star, StatusAmber, "Tunukiwa")
              OfferCategory.ALL -> Triple(Icons.Default.LocalOffer, PrimaryGreen, "Offer")
            }
            Card(
              shape = RoundedCornerShape(16.dp),
              colors = CardDefaults.cardColors(
                containerColor = if (isOfferEnabled) DarkSurface else DarkSurface.copy(alpha = 0.6f)
              ),
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 80.dp)
                .clickable {
                  selectedOfferForView = offer
                }
                .testTag("b5g_offer_card_${offer.id}")
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  modifier = Modifier.weight(1f)
                ) {
                  Box(
                    modifier = Modifier
                      .size(40.dp)
                      .clip(CircleShape)
                      .background(catColor.copy(alpha = if (isOfferEnabled) 0.18f else 0.08f)),
                    contentAlignment = Alignment.Center
                  ) {
                    Icon(
                      imageVector = catIcon,
                      contentDescription = catLabel,
                      tint = if (isOfferEnabled) catColor else catColor.copy(alpha = 0.5f),
                      modifier = Modifier.size(20.dp)
                    )
                  }

                  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = offer.name,
                      style = MaterialTheme.typography.titleMedium,
                      fontWeight = FontWeight.Bold,
                      color = if (isOfferEnabled) TextPrimary else TextSecondary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                      Text(
                        text = "$catLabel • KES ${offer.triggerAmount.toInt()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isOfferEnabled) PrimaryGreen else TextSecondary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                      if (offer.signature?.enabled == true) {
                        Surface(
                          shape = RoundedCornerShape(6.dp),
                          color = PrimaryGreen.copy(alpha = 0.16f)
                        ) {
                          Row(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                          ) {
                            Icon(
                              imageVector = Icons.Default.VerifiedUser,
                              contentDescription = "Signature active",
                              tint = PrimaryGreen,
                              modifier = Modifier.size(11.dp)
                            )
                            Text(
                              text = "Sig",
                              style = MaterialTheme.typography.labelSmall,
                              color = PrimaryGreen,
                              fontWeight = FontWeight.SemiBold
                            )
                          }
                        }
                      }
                    }
                  }
                }

                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                  Checkbox(
                    checked = isOfferEnabled,
                    onCheckedChange = { checked ->
                      B5gRepository.toggleOfferEnabled(offer.id, checked)
                      Toast.makeText(
                        context,
                        if (checked) "${offer.name} enabled" else "${offer.name} disabled",
                        Toast.LENGTH_SHORT
                      ).show()
                    },
                    colors = CheckboxDefaults.colors(
                      checkedColor = PrimaryGreen,
                      checkmarkColor = DarkBackground,
                      uncheckedColor = TextSecondary
                    ),
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("b5g_offer_enabled_checkbox_${offer.id}")
                  )
                  IconButton(
                    onClick = { onNavigate(B5gScreen.AddOffer(offer, offer.category)) },
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("b5g_edit_offer_${offer.id}")
                  ) {
                    Icon(
                      Icons.Default.Edit,
                      contentDescription = "Edit Offer",
                      tint = PrimaryGreen,
                      modifier = Modifier.size(18.dp)
                    )
                  }
                  IconButton(
                    onClick = {
                      selectedOfferForDelete = offer
                    },
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("b5g_delete_offer_${offer.id}")
                  ) {
                    Icon(
                      Icons.Default.DeleteOutline,
                      contentDescription = "Delete Offer",
                      tint = StatusRed,
                      modifier = Modifier.size(18.dp)
                    )
                  }
                }
              }
            }
          }
          item(key = "offers_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(80.dp)) }
        }
      }
    }
  }

  selectedOfferForView?.let { viewedOffer ->
    var draftSignature by remember(viewedOffer.id) {
      mutableStateOf(viewedOffer.signature ?: OfferSignature())
    }
    Dialog(
      onDismissRequest = { selectedOfferForView = null },
      properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
      Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = DarkBackground),
        modifier = Modifier
          .fillMaxWidth(0.94f)
          .heightIn(max = 680.dp)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = viewedOffer.name,
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "${viewedOffer.category.name} • KES ${viewedOffer.triggerAmount.toInt()}",
                style = MaterialTheme.typography.labelMedium,
                color = PrimaryGreen,
                fontWeight = FontWeight.SemiBold
              )
            }
            IconButton(
              onClick = { selectedOfferForView = null },
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(Icons.Default.Close, contentDescription = "Close", tint = TextSecondary)
            }
          }

          Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Text("USSD CODE", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
              Text(
                text = viewedOffer.ussdCode,
                style = MaterialTheme.typography.bodyLarge,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
              )
              if (viewedOffer.limitActiveHours) {
                Text(
                  text = "Active Hours: ${viewedOffer.startTime} - ${viewedOffer.endTime}",
                  style = MaterialTheme.typography.bodySmall,
                  color = TextSecondary
                )
              }
              val isViewedEnabled = viewedOffer.id !in settings.disabledOfferIds
              HorizontalDivider(color = BorderColor.copy(alpha = 0.45f))
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable { B5gRepository.toggleOfferEnabled(viewedOffer.id, !isViewedEnabled) },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text("Offer Enabled", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                  Text("Allow fulfillment for KES ${viewedOffer.triggerAmount.toInt()}", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                }
                Checkbox(
                  checked = isViewedEnabled,
                  onCheckedChange = { checked -> B5gRepository.toggleOfferEnabled(viewedOffer.id, checked) },
                  colors = CheckboxDefaults.colors(
                    checkedColor = PrimaryGreen,
                    checkmarkColor = DarkBackground,
                    uncheckedColor = TextSecondary
                  )
                )
              }
            }
          }

          OfferSignatureCard(
            ussdCode = viewedOffer.ussdCode,
            signature = draftSignature,
            onSignatureChange = { draftSignature = it },
            onSaveSignatureClick = { sigToSave ->
              val updated = viewedOffer.copy(
                signature = sigToSave.takeIf {
                  it.enabled ||
                    it.steps.isNotEmpty() ||
                    it.finalResponseSample.isNotBlank() ||
                    it.alternativeUssdCode.isNotBlank()
                }
              )
              B5gRepository.addOrUpdateLocalOffer(updated)
              selectedOfferForView = updated
              Toast.makeText(context, "Offer signature saved", Toast.LENGTH_SHORT).show()
            }
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            OutlinedButton(
              onClick = {
                selectedOfferForView = null
                onNavigate(B5gScreen.AddOffer(viewedOffer, viewedOffer.category))
              },
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
            ) {
              Icon(Icons.Default.Edit, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Edit Offer", color = PrimaryGreen, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
              onClick = {
                selectedOfferForView = null
                selectedOfferForDelete = viewedOffer
              },
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
            ) {
              Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = StatusRed, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }
  }

  selectedOfferForDelete?.let { offer ->
    AlertDialog(
      onDismissRequest = { selectedOfferForDelete = null },
      containerColor = DarkSurface,
      title = { Text(text = offer.name, color = TextPrimary) },
      text = { Text(text = "Delete this offer from your list?", color = TextSecondary) },
      confirmButton = {
        TextButton(
          onClick = {
            selectedOfferForDelete = null
            B5gRepository.deleteOffer(offer.id)
            Toast.makeText(context, "Offer deleted", Toast.LENGTH_SHORT).show()
          }
        ) {
          Icon(Icons.Default.Delete, contentDescription = null, tint = StatusRed, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { selectedOfferForDelete = null }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}
