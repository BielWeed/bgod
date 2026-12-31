// Os dois "locais" que o Compose do Android tem e o do computador não. Quem os preenche é a casca (telas/AppNoComputador.kt).
package androidx.compose.ui.platform

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

val LocalContext = staticCompositionLocalOf<Context> { error("LocalContext sem valor: a tela foi aberta fora da casca do computador") }

val LocalConfiguration = compositionLocalOf<Configuration> { error("LocalConfiguration sem valor: a tela foi aberta fora da casca do computador") }
