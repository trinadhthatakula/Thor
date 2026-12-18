// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import com.valhalla.superuser.utils.escapeForShell
import com.valhalla.thor.data.gateway.userIdOf
import com.valhalla.thor.data.source.local.freezerApplicationInfo
import com.valhalla.thor.data.source.local.freezerEnabledSetting
import com.valhalla.thor.data.source.local.freezerPlatformUsers
import com.valhalla.thor.data.source.local.freezerPlatformMarker
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.data.source.local.toFreezerUser
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.isUsablePackageName
import org.json.JSONArray
import org.json.JSONObject

/** One-shot reads from this installation's APK under the already paired shell UID. */
internal class WandaUserReadback(context: Context, private val connection: WandaConnection) {
    private val prefix = "CLASSPATH=${context.applicationInfo.sourceDir.escapeForShell()} app_process /system/bin " +
        "${WandaFreezerQuery::class.java.name} $thorUserId"

    private suspend fun read(query: String): JSONObject = connection.withShell {
        JSONObject(command("$prefix $query"))
    }

    suspend fun users(): List<FreezerUser> {
        val users = read("users").getJSONArray("users")
        return (0 until users.length()).map { index ->
            val user = users.getJSONObject(index)
            FreezerUser(user.getInt("id"), user.getInt("serial"), user.getString("name"), user.getBoolean("work"))
        }
    }

    private suspend fun read(user: FreezerUser, query: String, name: String? = null): JSONObject {
        require(user.id >= 0 && user.serial >= 0 && (name == null || isUsablePackageName(name)))
        return read("$query ${user.id} ${user.serial}" + (name?.let { " $it" } ?: ""))
    }

    suspend fun apps(user: FreezerUser): List<ApplicationInfo> {
        val apps = read(user, "apps").getJSONArray("apps")
        return (0 until apps.length()).map { apps.getJSONObject(it).asApp() }
    }

    suspend fun info(name: String, user: FreezerUser): ApplicationInfo? = read(user, "info", name).optJSONObject("app")?.asApp()
    suspend fun setting(name: String, user: FreezerUser): Int = read(user, "setting", name).getInt("setting")
    suspend fun marker(name: String, user: FreezerUser): String? = read(user, "marker", name).optString("marker").ifEmpty { null }

    private fun JSONObject.asApp() = ApplicationInfo().also {
        it.packageName = getString("name")
        it.flags = getInt("flags")
        it.enabled = getBoolean("enabled")
        it.publicSourceDir = optString("apk")
        it.sourceDir = it.publicSourceDir
        it.splitPublicSourceDirs = splitPaths("splitPublicSourceDirs")
        it.splitSourceDirs = splitPaths("splitSourceDirs")
        it.labelRes = optInt("labelRes")
        it.nonLocalizedLabel = optString("label").ifEmpty { null }
    }

    private fun JSONObject.splitPaths(key: String): Array<String>? =
        optJSONArray(key)?.let { paths -> Array(paths.length()) { paths.getString(it) } }
}

/** Reads the same package, user and launcher services as the Shizuku adapter. No listening endpoint. */
@Keep
internal object WandaFreezerQuery {
    @JvmStatic
    @RequiresApi(31)
    fun main(args: Array<String>) {
        check(Process.myUid() == Process.SHELL_UID)
        val current = args[0].toInt()
        val users = freezerPlatformUsers(service("user", "android.os.IUserManager"), current).mapNotNull { it.toFreezerUser() }
        val result = JSONObject()
        if (args[1] == "users") {
            result.put("users", JSONArray().apply {
                users.forEach { put(JSONObject().put("id", it.id).put("serial", it.serial).put("name", it.name).put("work", it.workProfile)) }
            })
        } else {
            val user = users.single { it.id == args[2].toInt() && it.serial == args[3].toInt() }
            val manager = service("package", "android.content.pm.IPackageManager")
            val name = args.getOrNull(4)
            when (args[1]) {
                "apps" -> result.put("apps", JSONArray().apply { apps(manager, user.id).forEach { put(it.asJson()) } })
                "info", "setting", "marker" -> {
                    require(name != null && isUsablePackageName(name))
                    when (args[1]) {
                        "info" -> result.put("app", freezerApplicationInfo(manager, name, user.id)?.asJson())
                        "setting" -> result.put("setting", freezerEnabledSetting(manager, name, user.id))
                        "marker" -> result.put("marker", freezerPlatformMarker(service("launcherapps", "android.content.pm.ILauncherApps"), name, user.id))
                    }
                }
                else -> error("Unknown freezer query")
            }
        }
        println(result)
    }

    private fun ApplicationInfo.asJson() = JSONObject().put("name", packageName).put("enabled", enabled)
        .put("flags", flags).put("apk", publicSourceDir).put("labelRes", labelRes).put("label", nonLocalizedLabel?.toString())
        .put("splitPublicSourceDirs", splitPublicSourceDirs?.let { JSONArray(it.toList()) })
        .put("splitSourceDirs", splitSourceDirs?.let { JSONArray(it.toList()) })

    @SuppressLint("PrivateApi")
    private fun service(name: String, type: String): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name)
        return requireNotNull(Class.forName("$type\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder))
    }

    @SuppressLint("PrivateApi")
    private fun apps(manager: Any, user: Int): List<ApplicationInfo> {
        val api = Class.forName("android.content.pm.IPackageManager")
        val flags = PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
        val slice = if (Build.VERSION.SDK_INT >= 33) {
            api.getMethod("getInstalledApplications", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(manager, flags.toLong(), user)
        } else api.getMethod("getInstalledApplications", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(manager, flags, user)
        return (slice.javaClass.getMethod("getList").invoke(slice) as List<*>).filterIsInstance<ApplicationInfo>()
            .filter { userIdOf(it.uid) == user && it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
    }
}
