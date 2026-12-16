package dev.ravindran.ythub.mobile

import androidx.compose.ui.res.stringResource
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CloudFilesSection() {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val transfer by CloudMedia.state.collectAsStateWithLifecycle()
    val music by MusicRepository.state.collectAsStateWithLifecycle()
    var files by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var usage by remember { mutableStateOf<JsonObject?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf<JsonObject?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    var message by remember { mutableStateOf("") }
    val popoverHost=LocalGlassPopoverHost.current
    var chooserBounds by remember { mutableStateOf(Rect.Zero) }
    suspend fun refresh() {try {files=CloudMedia.files();usage=CloudMedia.usage()} catch(_:Exception){message="Cloud files could not be loaded. Retry when connected."}}
    LaunchedEffect(transfer.busy) {if(!transfer.busy)refresh()}
    HorizontalDivider()
    Text(stringResource(R.string.ui_private_cloud_files),style=MaterialTheme.typography.titleLarge)
    usage?.let {Text("${it.get("used_bytes").asLong/1048576} MB reserved or stored / ${it.get("quota_bytes").asLong/1048576} MB")}
    Text(stringResource(R.string.ui_upload_only_music_you_own_or_are_authorized_to_s),style=MaterialTheme.typography.bodySmall)
    Box {
        OutlinedButton(onClick={if(!chooserBounds.isEmpty)popoverHost?.recordTrigger(chooserBounds);menu=true},enabled=!transfer.busy,
            modifier=Modifier.onGloballyPositioned { chooserBounds=it.boundsInRoot() }) {Text(music.tracks.find {it.id==selected}?.title ?: "Choose a local song")}
        if(menu) GlassActionPopover("Choose a local song",{menu=false},panelWidth=300.dp) {
            music.tracks.filter {it.available && !it.uri.startsWith("cloud://")}.forEach {track ->
                GlassMenuItem(text={Text(track.title,maxLines=1)},onClick={selected=track.id;menu=false})
            }
        }
    }
    Row {Checkbox(allowed,{allowed=it});Text(stringResource(R.string.ui_i_m_authorized_to_store_this_audio),Modifier.padding(top=12.dp))}
    Button(onClick={music.tracks.find {it.id==selected}?.let {CloudMedia.upload(context.applicationContext,it,retry)}},enabled=allowed&&selected!=null&&!transfer.busy){Text(if(retry==null) "Upload selected song" else "Retry selected upload")}
    if(transfer.busy){LinearProgressIndicator(progress={transfer.progress/100f},modifier=Modifier.fillMaxWidth());TextButton(onClick={CloudMedia.cancel()}){Text(stringResource(R.string.ui_cancel_transfer))}}
    if(transfer.message.isNotBlank())Text(transfer.message)
    files.forEach {record ->
        val status=record.get("status").asString
        Text(record.get("display_name").asString,style=MaterialTheme.typography.titleSmall)
        Text("${record.get("bytes").asLong/1024} KB · $status",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(status=="ready")TextButton(onClick={CloudMedia.download(context.applicationContext,record)},enabled=!transfer.busy){Text(stringResource(R.string.ui_download_to_phone))}
            else TextButton(onClick={retry=record;message="Select the original local song, then retry the upload."},enabled=!transfer.busy){Text(stringResource(R.string.ui_retry_upload))}
            TextButton(onClick={deleting=record},enabled=!transfer.busy){Text(stringResource(R.string.ui_remove_cloud_copy))}
        }
    }
    TextButton(onClick={scope.launch {refresh()}},enabled=!transfer.busy){Text(stringResource(R.string.ui_refresh_files))}
    if(message.isNotBlank())Text(message)
    deleting?.let {record -> GlassConfirmDialog(onDismissRequest={deleting=null},title={Text(stringResource(R.string.ui_delete_cloud_copy_2))},text={Text(stringResource(R.string.ui_this_removes_the_private_cloud_file_files_alread))},confirmButton={TextButton(onClick={deleting=null;scope.launch {try {CloudMedia.action("delete",record.get("id").asString);refresh()}catch(_:Exception){message="Deletion did not complete. Retry when connected."}}}){Text(stringResource(R.string.ui_delete_cloud_copy))}},dismissButton={TextButton(onClick={deleting=null}){Text(stringResource(R.string.ui_cancel))}})}
}

@Composable
fun AccountExportButton() {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var message by remember {mutableStateOf("")}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if(uri!=null)scope.launch {
        try {withContext(Dispatchers.IO) {
            val owner=CloudAccount.state.value.userId ?: error("Sign in first")
            val result=JsonObject()
            for(table in listOf("profiles","user_devices","library_items","playlists","playlist_items","favorites","playback_history","playback_preferences","cloud_objects")) {
                val rows=JsonArray();var offset=0
                val key=if(table=="favorites") "library_item_id" else if(table=="playback_preferences") "user_id" else "id"
                while(true) {val page=CloudAccount.api("/rest/v1/$table?select=*&order=$key&limit=500&offset=$offset",expectedOwner=owner).asJsonArray;rows.addAll(page);if(page.size()<500)break;offset+=500};result.add(table,rows)
            }
            context.contentResolver.openOutputStream(uri,"wt")?.bufferedWriter()?.use {it.write(result.toString())} ?: error("File unavailable")
        };message="Account metadata exported. Audio files are not included."} catch(_:Exception){message="Export failed. Retry when connected."}
    } }
    AccountActionButton("Export account data", Icons.Outlined.FileDownload, {launcher.launch("hertix-account-export.json")}, subtitle=stringResource(R.string.ui_save_your_account_metadata_as_json))
    if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
