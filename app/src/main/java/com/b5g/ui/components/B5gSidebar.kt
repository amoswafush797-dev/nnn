package com.b5g.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.b5g.model.B5gScreen
import com.b5g.model.HostConnectionState
import com.b5g.model.HostConnectionStatus
import com.b5g.ui.theme.*

private data class B5gNavItem(
  val title: String,
  val icon: ImageVector,
  val screen: B5gScreen
)

private val B5gSidebarNavItems = listOf(
  B5gNavItem("Home", Icons.Default.Home, B5gScreen.Dashboard),
  B5gNavItem("Analytics", Icons.Default.Insights, B5gScreen.Analytics),
  B5gNavItem("Offers", Icons.Default.LocalOffer, B5gScreen.MyOffers),
  B5gNavItem("AutoReply", Icons.Default.MarkChatRead, B5gScreen.AutoReplyList),
  B5gNavItem("Customers", Icons.Default.People, B5gScreen.CustomersBlacklist),
  B5gNavItem("Subscription", Icons.Default.CardMembership, B5gScreen.Subscription),
  B5gNavItem("Settings", Icons.Default.Settings, B5gScreen.Settings),
  B5gNavItem("Updates", Icons.Default.SystemUpdate, B5gScreen.Updates)
)

@Composable
fun B5gSidebar(
  currentScreen: B5gScreen,
  connectionStatus: HostConnectionStatus,
  onNavigate: (B5gScreen) -> Unit,
  onCloseDrawer: () -> Unit,
  onLogout: () -> Unit
) {
  ModalDrawerSheet(
    drawerContainerColor = DarkSurface,
    drawerContentColor = TextPrimary
  ) {
    Column(
      modifier = Modifier
        .fillMaxHeight()
        .width(300.dp)
        .verticalScroll(rememberScrollState())
        .padding(20.dp)
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(bottom = 14.dp)
      ) {
        Image(
          painter = painterResource(id = R.drawable.logo),
          contentDescription = "B5G Logo",
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column {
          Text(
            text = "B5G",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
          )
          Text(
            text = "v1.0.5",
            style = MaterialTheme.typography.bodySmall,
            color = PrimaryGreen,
            fontWeight = FontWeight.SemiBold
          )
        }
      }

      HorizontalDivider(color = BorderColor, modifier = Modifier.padding(bottom = 10.dp))

      B5gSidebarNavItems.forEach { item ->
        val isSelected = when (item.screen) {
          is B5gScreen.Dashboard -> currentScreen is B5gScreen.Dashboard
          is B5gScreen.Analytics -> currentScreen is B5gScreen.Analytics
          is B5gScreen.QuickDial -> currentScreen is B5gScreen.QuickDial
          is B5gScreen.MyOffers -> currentScreen is B5gScreen.MyOffers || currentScreen is B5gScreen.AddOffer
          is B5gScreen.AutoReplyList -> currentScreen is B5gScreen.AutoReplyList || currentScreen is B5gScreen.CreateAutoReply
          is B5gScreen.ConnectHost -> currentScreen is B5gScreen.ConnectHost
          is B5gScreen.CustomersBlacklist -> currentScreen is B5gScreen.CustomersBlacklist
          is B5gScreen.Subscription -> currentScreen is B5gScreen.Subscription
          is B5gScreen.Settings -> currentScreen is B5gScreen.Settings || currentScreen is B5gScreen.AuthorizedSenders
          is B5gScreen.Updates -> currentScreen is B5gScreen.Updates
          else -> false
        }

        NavigationDrawerItem(
          label = { Text(item.title, maxLines = 1) },
          selected = isSelected,
          onClick = {
            onNavigate(item.screen)
            onCloseDrawer()
          },
          icon = { Icon(item.icon, contentDescription = null) },
          colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = PrimaryGreen.copy(alpha = 0.2f),
            selectedTextColor = PrimaryGreen,
            selectedIconColor = PrimaryGreen,
            unselectedTextColor = TextSecondary,
            unselectedIconColor = TextSecondary
          ),
          modifier = Modifier.padding(vertical = 2.dp)
        )
      }

      Spacer(modifier = Modifier.weight(1f))
      HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 10.dp))

      NavigationDrawerItem(
        label = { Text("Logout", color = StatusRed) },
        selected = false,
        onClick = {
          onCloseDrawer()
          onLogout()
        },
        icon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, tint = StatusRed) },
        colors = NavigationDrawerItemDefaults.colors(
          unselectedTextColor = StatusRed,
          unselectedIconColor = StatusRed
        )
      )
    }
  }
}
