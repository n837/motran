package com.example.myapplication

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts

/** 폰에 저장된 영상·음성 파일을 골라 앱 플레이어(자막)로 재생 */
object LocalVideo {
    /** onCreate에서 등록해 두고, 버튼에서 launch(TYPES) 호출 */
    fun register(a: ComponentActivity): ActivityResultLauncher<Array<String>> =
        a.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            // 나중에 다시 열 수 있게 읽기 권한 유지
            runCatching { a.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            a.startActivity(Intent(a, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_URL, uri.toString()))
        }

    val TYPES = arrayOf("video/*", "audio/*")
}
