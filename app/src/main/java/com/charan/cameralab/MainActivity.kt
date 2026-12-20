package com.charan.cameralab

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ContentUris
import android.net.Uri
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import android.hardware.camera2.CaptureRequest
import android.util.Range
import android.util.Size
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import android.database.Cursor

private val Bg=Color(0xFF080A0F); private val Card=Color(0xFF171B24); private val Mint=Color(0xFF25D6C5); private val Muted=Color(0xFFA2A9B8)
private data class Lens(val id:String,val name:String,val facing:Int,val focal:String,val cameraXAvailable:Boolean,val physicalCameraId:String?=null){val key:String get()=physicalCameraId?.let{"physical:$it"}?: "device:$id"}
private data class SensorInfo(
 val id:String, val kind:String, val facing:String, val focal:String,
 val pixels:String, val hardware:String, val flash:String, val autofocus:String,
 val capabilities:String, val standalone:Boolean, val rawSupported:Boolean,
 val parentCameraId:String? = null
)
private data class GalleryItem(val uri:Uri,val name:String,val kind:String,val size:Long,val date:Long)
private data class VideoCaptureCapabilities(val fpsRanges:List<Range<Int>>,val electronicStabilization:Boolean,val opticalStabilization:Boolean)
private fun scanVideoCaptureCapabilities(context:Context,id:String?):VideoCaptureCapabilities{
 if(id==null)return VideoCaptureCapabilities(emptyList(),false,false)
 val manager=context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
 val c=manager.getCameraCharacteristics(id)
 val fps=c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.distinct()?.sortedWith(compareBy<Range<Int>>({it.lower},{it.upper})).orEmpty()
 val eis=c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)==true
 val ois=c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)==true
 return VideoCaptureCapabilities(fps,eis,ois)
}

private class PreviewHealthAnalyzer(
 private val onHealth:(String,Long)->Unit
):ImageAnalysis.Analyzer{
 private var lastReport=0L
 private var darkFrames=0
 private var frameCount=0L
 override fun analyze(image:ImageProxy){
  try{
   val now=android.os.SystemClock.elapsedRealtime()
   val plane=image.planes.firstOrNull()
   val buffer=plane?.buffer
   var mean=255.0
   if(buffer!=null){
    val data=buffer.duplicate()
    val rowStride=plane.rowStride
    val pixelStride=plane.pixelStride
    var total=0L;var samples=0
    val stepX=(image.width/32).coerceAtLeast(1)
    val stepY=(image.height/24).coerceAtLeast(1)
    var y=0
    while(y<image.height){
     var x=0
     while(x<image.width){
      val index=y*rowStride+x*pixelStride
      if(index>=0&&index<data.limit()){total+=(data.get(index).toInt() and 0xff);samples++}
      x+=stepX
     }
     y+=stepY
    }
    if(samples>0)mean=total.toDouble()/samples
   }
   frameCount++
   if(mean<12.0)darkFrames++ else darkFrames=0
   if(now-lastReport>=1000L){
    lastReport=now
    val label=if(darkFrames>=12)"Preview frames appear very dark" else "Preview frames received"
    onHealth(label,now)
   }
  }catch(_:Exception){}finally{image.close()}
 }
}
private fun loadGallery(context:Context):List<GalleryItem>{
 val resolver=context.contentResolver
 val found=mutableListOf<GalleryItem>()
 fun read(collection:Uri,kind:String,relativePath:String){
  val projection=arrayOf(MediaStore.MediaColumns._ID,MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.SIZE,MediaStore.MediaColumns.DATE_ADDED)
  try{val selection=if(Build.VERSION.SDK_INT>=29)"${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" else "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?";val selectionArgs=if(Build.VERSION.SDK_INT>=29)arrayOf("$relativePath/%")else arrayOf("CameraLab_%");resolver.query(collection,projection,selection,selectionArgs,"${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use{c->
   val idCol=c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);val nameCol=c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);val sizeCol=c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);val dateCol=c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
   while(c.moveToNext()){val id=c.getLong(idCol);found.add(GalleryItem(ContentUris.withAppendedId(collection,id),c.getString(nameCol)?:"CameraLab media",kind,c.getLong(sizeCol),c.getLong(dateCol)))}
  }}catch(_:Exception){}
 }
 read(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,"PHOTO","Pictures/CameraLab")
 read(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,"VIDEO","Movies/CameraLab")
 return found.sortedByDescending{it.date}
}
private fun diagnoseCamera(context:Context,id:String?):String{
 if(id==null)return "No camera selected. Scan could not start."
 return try{val manager=context.getSystemService(Context.CAMERA_SERVICE) as CameraManager;val c=manager.getCameraCharacteristics(id);val active=c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);val pixels=c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);val exposure=c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);val af=c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.joinToString{mode->when(mode){CaptureRequest.CONTROL_AF_MODE_OFF->"Off";CaptureRequest.CONTROL_AF_MODE_AUTO->"Auto";CaptureRequest.CONTROL_AF_MODE_MACRO->"Macro";CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO->"Continuous video";CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE->"Continuous photo";else->mode.toString()}}?:"Not reported";val stab=c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.joinToString()?:"Not reported";val facing=when(c.get(CameraCharacteristics.LENS_FACING)){CameraCharacteristics.LENS_FACING_FRONT->"Front";CameraCharacteristics.LENS_FACING_BACK->"Rear";CameraCharacteristics.LENS_FACING_EXTERNAL->"External";else->"Unknown"};buildString{append("Camera ID: $id\\nFacing: $facing\\nHardware level: ${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}\\nSensor pixels: ${pixels?.width} × ${pixels?.height}\\nActive array: ${active?.width()} × ${active?.height()}\\nExposure compensation: $exposure\\nAutofocus modes: $af\\nVideo stabilization modes: $stab\\nFlash reported: ${c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)}\\nMax digital zoom: ${c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)}");if(Build.VERSION.SDK_INT>=30)append("\\nZoom ratio range: ${c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)}");append("\\nResult: metadata readable. This is not a physical sensor health test.")}}catch(e:Exception){"Diagnostic failed for camera $id: ${e.message}"}
}
private fun scanCameraSensors(context:Context):List<SensorInfo>{
 val manager=context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
 val standaloneIds=manager.cameraIdList.toSet()
 val logicalPhysical=linkedMapOf<String,String>()

 // Physical IDs are reported by a logical multi-camera. On Android 10+,
 // CameraManager can query metadata for physical IDs even when they cannot
 // be opened as independent camera devices.
 for(parentId in manager.cameraIdList){
  try{
   val parent=manager.getCameraCharacteristics(parentId)
   if(Build.VERSION.SDK_INT>=28){
    parent.physicalCameraIds.forEach{physicalId->
     if(!logicalPhysical.containsKey(physicalId))logicalPhysical[physicalId]=parentId
    }
   }
  }catch(_:Exception){}
 }

 val allIds=linkedSetOf<String>().apply{
  addAll(manager.cameraIdList)
  if(Build.VERSION.SDK_INT>=29)addAll(logicalPhysical.keys)
 }

 return allIds.map{id->
  val parentId=logicalPhysical[id]
  try{
   val c=manager.getCameraCharacteristics(id)
   val facing=when(c.get(CameraCharacteristics.LENS_FACING)){
    CameraCharacteristics.LENS_FACING_FRONT->"Front"
    CameraCharacteristics.LENS_FACING_BACK->"Rear"
    CameraCharacteristics.LENS_FACING_EXTERNAL->"External"
    else->"Unknown"
   }
   val focal=c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString{ "%.1f mm".format(it) }?: "Not reported"
   val px=c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let{"${it.width} × ${it.height}"}?: "Not reported"
   val hw=when(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)){
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY->"Legacy"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED->"Limited"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL->"Full"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3->"Level 3"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL->"External"
    else->"Unknown"
   }
   val caps=c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet()?:emptySet()
   val names=mutableListOf<String>()
   if(caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE))names.add("Photo/video")
   if(caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR))names.add("Manual sensor")
   if(caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW))names.add("RAW")
   if(caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT))names.add("Depth")
   if(Build.VERSION.SDK_INT>=28&&caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA))names.add("Logical multi-camera")
   SensorInfo(
    id,
    if(parentId!=null)"Physical sensor" else if(caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA))"Logical multi-camera" else "Camera device",
    facing,focal,px,hw,
    if(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)==true)"Yes" else "No/unknown",
    if(c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)!=null)"Reported" else "Not reported",
    names.joinToString().ifEmpty{"No extra capabilities reported"},
    id in standaloneIds,
    caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW),
    parentId
   )
  }catch(e:Exception){
   // Keep the ID visible even when the vendor does not expose full metadata.
   SensorInfo(
    id,
    if(parentId!=null)"Physical sensor" else "Camera device",
    "Unknown","Not reported","Not reported","Unknown","Unknown","Unknown",
    "Metadata unavailable: ${e.message?: "vendor camera service error"}",
    id in standaloneIds,false,parentId
   )
  }
 }.sortedWith(compareBy<SensorInfo>({it.facing!="Rear"},{it.kind=="Physical sensor"},{it.id}))
}

private fun scanCameraLenses(context:Context,cameraXIds:Set<String>):List<Lens>{
 val manager=context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
 val standaloneIds=manager.cameraIdList.toSet()
 val result=mutableListOf<Lens>()
 val physicalOwners=linkedMapOf<String,String>()
 // Scan every Camera2 device, not only the subset exposed by CameraX.
 // CameraX availability controls whether a logical device can be selected in the normal preview.
 manager.cameraIdList.forEach{id->
  try{
   val c=manager.getCameraCharacteristics(id)
   val facing=c.get(CameraCharacteristics.LENS_FACING)?:CameraSelector.LENS_FACING_BACK
   val focal=c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()?:0f
   val focalText=if(focal>0f)"%.1f mm".format(Locale.US,focal) else "Focal length unavailable"
   val name=when(facing){
    CameraSelector.LENS_FACING_BACK->"Rear camera"
    CameraSelector.LENS_FACING_FRONT->"Front camera"
    else->"External camera"
   }
   result.add(Lens(id,name,facing,focalText,id in cameraXIds))
   if(Build.VERSION.SDK_INT>=28){
    c.physicalCameraIds.forEach{physicalId->physicalOwners.putIfAbsent(physicalId,id)}
   }
  }catch(_:Exception){}
 }
 // Add every reported physical sensor to the inventory. A physical sensor is
 // selectable only when its parent is a CameraX device and Android reports
 // logical multi-camera support plus a usable preview output configuration.
 physicalOwners.forEach{(physicalId,parentId)->
  try{
   val parent=manager.getCameraCharacteristics(parentId)
   val caps=parent.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
   val physical=if(Build.VERSION.SDK_INT>=29)manager.getCameraCharacteristics(physicalId) else parent
   val facing=physical.get(CameraCharacteristics.LENS_FACING)
    ?:parent.get(CameraCharacteristics.LENS_FACING)?:CameraSelector.LENS_FACING_BACK
   val focal=physical.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()?:0f
   val streamMap=physical.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    ?:parent.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
   val hasPreview=try{!streamMap?.getOutputSizes(android.graphics.SurfaceTexture::class.java).isNullOrEmpty()}catch(_:Exception){false}
   val supported=Build.VERSION.SDK_INT>=28 &&
    caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) &&
    parentId in cameraXIds && hasPreview
   val focalText=if(focal>0f)"%.1f mm".format(Locale.US,focal) else "Focal length unavailable"
   result.add(Lens(parentId,"Physical lens",facing,focalText,supported,physicalId))
  }catch(_:Exception){
   result.add(Lens(parentId,"Physical sensor",CameraSelector.LENS_FACING_BACK,
    "Metadata unavailable",false,physicalId))
  }
 }
 // Give lenses useful labels based on focal-length ordering, while retaining
 // all camera IDs and physical sensors even when metadata is incomplete.
 val rear=result.filter{it.facing==CameraSelector.LENS_FACING_BACK}
 val front=result.filter{it.facing==CameraSelector.LENS_FACING_FRONT}
 fun classify(items:List<Lens>,lens:Lens):String{
  val values=items.mapNotNull{it.focal.removeSuffix(" mm").toFloatOrNull()}.filter{it>0f}.sorted()
  val focal=lens.focal.removeSuffix(" mm").toFloatOrNull()?:return if(lens.physicalCameraId!=null)"Rear physical lens" else "Rear camera"
  if(values.size<2)return if(lens.physicalCameraId!=null)"Rear lens" else "Rear camera"
  val min=values.first();val max=values.last()
  return when{
   focal<=min*1.12f && max/min>=1.5f->"Ultra-wide"
   focal>=max*.88f && max/min>=1.5f->"Telephoto"
   else->"Main / wide"
  }
 }
 return result.map{lens->
  val group=if(lens.facing==CameraSelector.LENS_FACING_FRONT)front else rear
  val label=if(lens.facing==CameraSelector.LENS_FACING_BACK)classify(group,lens)
   else if(lens.facing==CameraSelector.LENS_FACING_FRONT)"Front selfie" else "External"
  lens.copy(name=if(lens.physicalCameraId!=null)label else if(group.size>1)"$label camera" else label)
 }.distinctBy{it.key}
  .sortedWith(compareBy<Lens>({it.facing!=CameraSelector.LENS_FACING_BACK},{it.physicalCameraId==null},{it.focal},{it.id}))
}

class MainActivity:ComponentActivity(){
 private var allowed by mutableStateOf(false)
 private val ask=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ allowed=it[Manifest.permission.CAMERA]==true }
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);allowed=ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED
 setContent{MaterialTheme(colorScheme=darkColorScheme(primary=Mint,background=Bg,surface=Card,onPrimary=Bg)){CameraScreen(allowed){ask.launch(buildList{add(Manifest.permission.CAMERA);add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT<=Build.VERSION_CODES.P)add(Manifest.permission.WRITE_EXTERNAL_STORAGE)}.toTypedArray())}}}
 if(!allowed)ask.launch(arrayOf(Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO))}
}

@Composable
private fun GalleryThumbnail(item:GalleryItem){
 val context=androidx.compose.ui.platform.LocalContext.current
 var thumbnail by remember(item.uri){mutableStateOf<Bitmap?>(null)}
 LaunchedEffect(item.uri){
  thumbnail=withContext(Dispatchers.IO){
   if(Build.VERSION.SDK_INT>=29){
    try{context.contentResolver.loadThumbnail(item.uri,Size(192,192),null)}
    catch(_:Exception){null}
   }else null
  }
 }
 Box(Modifier.size(68.dp).clip(RoundedCornerShape(10.dp)).background(Card),contentAlignment=Alignment.Center){
  val bitmap=thumbnail
  if(bitmap!=null)Image(bitmap.asImageBitmap(),contentDescription=if(item.kind=="PHOTO")"Photo thumbnail" else "Video thumbnail",modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
  else Text(if(item.kind=="PHOTO")"▧" else "▶",color=Mint,fontSize=22.sp)
  if(item.kind=="VIDEO")Text("▶",color=Color.White,fontSize=10.sp,modifier=Modifier.align(Alignment.BottomEnd).padding(4.dp))
 }
}

@Composable
private fun GalleryMediaViewer(items:List<GalleryItem>,index:Int,onIndexChange:(Int)->Unit,onDismiss:()->Unit){
 if(index !in items.indices)return
 val item=items[index]
 var videoView by remember(item.uri){mutableStateOf<android.widget.VideoView?>(null)}
 DisposableEffect(item.uri){onDispose{try{videoView?.stopPlayback()}catch(_:Exception){};videoView=null}}
 androidx.compose.ui.window.Dialog(onDismissRequest=onDismiss,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
  Column(Modifier.fillMaxSize().background(Color(0xFF05070A)).padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally){
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    Column(Modifier.weight(1f)){Text(item.name,color=Color.White,fontSize=13.sp,fontWeight=FontWeight.Bold,maxLines=1);Text("${item.kind} • ${index+1} of ${items.size}",color=Muted,fontSize=10.sp)}
    TextButton(onClick=onDismiss){Text("Close",color=Color.White)}
   }
   Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
    if(item.kind=="PHOTO"){
     AndroidView(factory={context->android.widget.ImageView(context).apply{scaleType=android.widget.ImageView.ScaleType.FIT_CENTER;setBackgroundColor(android.graphics.Color.BLACK);setImageURI(item.uri)}},update={view->if(view.tag!=item.uri){view.tag=item.uri;view.setImageURI(item.uri)}},modifier=Modifier.fillMaxSize())
    }else{
     AndroidView(factory={context->android.widget.VideoView(context).also{view->videoView=view;view.tag=item.uri;view.setVideoURI(item.uri);val controls=android.widget.MediaController(context);controls.setAnchorView(view);view.setMediaController(controls);view.setOnPreparedListener{player->player.isLooping=true;view.start()}}},update={view->if(view.tag!=item.uri){view.tag=item.uri;view.setVideoURI(item.uri);val controls=android.widget.MediaController(view.context);controls.setAnchorView(view);view.setMediaController(controls);view.setOnPreparedListener{player->player.isLooping=true;view.start()}}},modifier=Modifier.fillMaxWidth().aspectRatio(16f/9f))
    }
   }
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
    TextButton(enabled=index>0,onClick={onIndexChange(index-1)}){Text("‹ Previous",color=Color.White)}
    TextButton(enabled=index<items.lastIndex,onClick={onIndexChange(index+1)}){Text("Next ›",color=Color.White)}
   }
  }
 }
}
@Composable private fun CameraScreen(allowed:Boolean,ask:()->Unit){
 val ctx=androidx.compose.ui.platform.LocalContext.current; val owner=LocalLifecycleOwner.current; val analysisExecutor=remember{java.util.concurrent.Executors.newSingleThreadExecutor()}; DisposableEffect(Unit){onDispose{analysisExecutor.shutdown()}}
 var provider by remember{mutableStateOf<ProcessCameraProvider?>(null)}; var previewView by remember{mutableStateOf<PreviewView?>(null)}; var physicalPreviewView by remember{mutableStateOf<TextureView?>(null)}; var physicalLensController by remember{mutableStateOf<PhysicalLensPreviewController?>(null)}; var selectedPhysicalCameraId by remember{mutableStateOf<String?>(null)}; var slowMotionTextureView by remember{mutableStateOf<TextureView?>(null)}
 var lenses by remember{mutableStateOf<List<Lens>>(emptyList())}; var sensorInventory by remember{mutableStateOf<List<SensorInfo>>(emptyList())}; var chosen by remember{mutableStateOf<String?>(null)}
 var previewHealth by remember{mutableStateOf("Waiting for preview frames")}; var lastFrameAt by remember{mutableLongStateOf(0L)}; var analysisEnabled by remember{mutableStateOf(true)}; var recoveryToken by remember{mutableIntStateOf(0)}; var recoveryAttempts by remember{mutableIntStateOf(0)}; var camera by remember{mutableStateOf<Camera?>(null)}; var photo by remember{mutableStateOf<ImageCapture?>(null)}; var video by remember{mutableStateOf<VideoCapture<Recorder>?>(null)}
 var galleryViewerIndex by remember{mutableIntStateOf(-1)}; var cameraPanel by remember{mutableStateOf<String?>(null)}; var mode by remember{mutableStateOf("PHOTO")}; var photoResolution by remember{mutableStateOf("12 MP")}; var photoAspect by remember{mutableStateOf("4:3")}; var photoTimer by remember{mutableIntStateOf(0)}; var timerCountdown by remember{mutableIntStateOf(0)}; var captureInProgress by remember{mutableStateOf(false)}; var rawCaptureInProgress by remember{mutableStateOf(false)}; val scope=rememberCoroutineScope(); var flash by remember{mutableIntStateOf(ImageCapture.FLASH_MODE_OFF)}; var zoom by remember{mutableFloatStateOf(1f)}; var ev by remember{mutableIntStateOf(0)}
 var recording by remember{mutableStateOf<Recording?>(null)}; var recordStarting by remember{mutableStateOf(false)}; var recOn by remember{mutableStateOf(false)}; var recPaused by remember{mutableStateOf(false)}; var recordedMillis by remember{mutableLongStateOf(0L)}; var selectedQuality by remember{mutableStateOf(Quality.FHD)}; var galleryItems by remember{mutableStateOf<List<GalleryItem>>(emptyList())}; var diagnosticText by remember{mutableStateOf("")}; var status by remember{mutableStateOf("Initializing camera")}; var gridOn by remember{mutableStateOf(false)}; var focusPoint by remember{mutableStateOf<Offset?>(null)}; var manualEnabled by remember{mutableStateOf(false)}; var iso by remember{mutableFloatStateOf(200f)}; var shutterSeconds by remember{mutableFloatStateOf(1f/100f)}; var focusDiopters by remember{mutableFloatStateOf(0f)}; var whiteBalance by remember{mutableIntStateOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)}; var videoCapabilities by remember{mutableStateOf(VideoCaptureCapabilities(emptyList(),false,false))}; var selectedFpsRange by remember{mutableStateOf<Range<Int>?>(null)}; var videoEisEnabled by remember{mutableStateOf(false)}; var videoOisEnabled by remember{mutableStateOf(false)}; var highSpeedProfiles by remember{mutableStateOf<List<HighSpeedProfile>>(emptyList())}; var selectedHighSpeedProfile by remember{mutableStateOf<HighSpeedProfile?>(null)}; var slowMotionRecorder by remember{mutableStateOf<HighSpeedVideoRecorder?>(null)}
 val latestPhysicalController by rememberUpdatedState(physicalLensController)
 val physicalLensSelected by rememberUpdatedState(selectedPhysicalCameraId!=null)
 DisposableEffect(owner){
  var wasStopped=false
  val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
   if(event==androidx.lifecycle.Lifecycle.Event.ON_STOP){
    wasStopped=true
    latestPhysicalController?.stop()
   }
   if(event==androidx.lifecycle.Lifecycle.Event.ON_START&&wasStopped){
    wasStopped=false
    if(physicalLensSelected)recoveryToken++
   }
  }
  owner.lifecycle.addObserver(observer)
  onDispose{owner.lifecycle.removeObserver(observer);latestPhysicalController?.stop()}
 }
 LaunchedEffect(chosen,selectedPhysicalCameraId){
  try{
   videoCapabilities=scanVideoCaptureCapabilities(ctx,selectedPhysicalCameraId?:chosen)
   selectedFpsRange=null
   videoEisEnabled=false
   videoOisEnabled=false
   highSpeedProfiles=HighSpeedVideo.profiles(ctx,chosen)
   selectedHighSpeedProfile=highSpeedProfiles.firstOrNull()
  }catch(e:Exception){
   videoCapabilities=VideoCaptureCapabilities(emptyList(),false,false)
   selectedFpsRange=null
   videoEisEnabled=false
   videoOisEnabled=false
   highSpeedProfiles=emptyList()
   selectedHighSpeedProfile=null
   status="Video capabilities unavailable: ${e.message}"
  }
 }
 LaunchedEffect(allowed){if(allowed){try{sensorInventory=scanCameraSensors(ctx)}catch(e:Exception){status="Sensor scan failed: ${e.message}"};val f=ProcessCameraProvider.getInstance(ctx);f.addListener({try{val p=f.get();provider=p;val cameraXIds=p.availableCameraInfos.mapNotNull{ci->try{Camera2CameraInfo.from(ci).cameraId}catch(_:Exception){null}}.toSet();lenses=scanCameraLenses(ctx,cameraXIds);val defaultLens=lenses.firstOrNull{it.physicalCameraId==null&&it.facing==CameraSelector.LENS_FACING_BACK}?:lenses.firstOrNull{it.physicalCameraId==null};chosen=chosen?.takeIf{id->lenses.any{it.id==id&&it.physicalCameraId==null&&it.cameraXAvailable}}?:defaultLens?.id;selectedPhysicalCameraId=null;status="Ready • ${lenses.size} selectable camera/lens options"}catch(e:Exception){status=e.message?: "Camera error"}},ContextCompat.getMainExecutor(ctx))}}
 LaunchedEffect(provider,chosen,selectedPhysicalCameraId,previewView,physicalPreviewView,allowed,selectedQuality,photoResolution,photoAspect,recoveryToken,rawCaptureInProgress,mode,recOn,recordStarting){
 val p=provider?:return@LaunchedEffect
 if(selectedPhysicalCameraId!=null){
  p.unbindAll()
  camera=null;photo=null;video=null
  val textureView=physicalPreviewView
  if(textureView==null){status="Preparing direct physical-lens preview…";return@LaunchedEffect}
  if(Build.VERSION.SDK_INT<28){status="Direct physical-lens preview requires Android 9 or newer";return@LaunchedEffect}
  physicalLensController?.stop()
  val physicalController=PhysicalLensPreviewController(
   ctx,chosen?:return@LaunchedEffect,selectedPhysicalCameraId!!,textureView
  ){message->ContextCompat.getMainExecutor(ctx).execute{status=message}}
  physicalLensController=physicalController
  physicalController.start()
  return@LaunchedEffect
 }
 physicalLensController?.stop()
 physicalLensController=null
 if(rawCaptureInProgress){p.unbindAll();camera=null;photo=null;video=null;status="Camera2 RAW capture in progress";return@LaunchedEffect}
 if(mode=="SLOW_MO"&&(recOn||recordStarting)){p.unbindAll();camera=null;photo=null;video=null;status="Starting Camera2 high-speed session";return@LaunchedEffect}
 val id=chosen?:return@LaunchedEffect
 val surface=previewView
 if(!allowed||surface==null)return@LaunchedEffect
 camera=null;photo=null;video=null
 var opened=false
 repeat(2){attempt->
  if(!opened){
   try{
    if(attempt>0)delay(700)
    p.unbindAll()
    val selector=CameraSelector.Builder().addCameraFilter{list->list.filter{Camera2CameraInfo.from(it).cameraId==id}}.build()
    val pv=Preview.Builder().build()
    val resolutionSize=when(photoAspect){
     "16:9"->when(photoResolution){"4 MP"->android.util.Size(2560,1440);"8 MP"->android.util.Size(3840,2160);else->android.util.Size(4032,2268)}
     "1:1"->when(photoResolution){"4 MP"->android.util.Size(2048,2048);"8 MP"->android.util.Size(2880,2880);else->android.util.Size(3264,3264)}
     else->when(photoResolution){"4 MP"->android.util.Size(1920,1440);"8 MP"->android.util.Size(3264,2448);else->android.util.Size(4032,3024)}
    }
    val cap=ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setTargetResolution(resolutionSize).build()
    val rec=Recorder.Builder().setQualitySelector(QualitySelector.from(selectedQuality,FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))).build()
    val vc=VideoCapture.withOutput(rec)
    val analysis=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
    analysis.setAnalyzer(analysisExecutor,PreviewHealthAnalyzer{health,stamp->ContextCompat.getMainExecutor(ctx).execute{previewHealth=health;lastFrameAt=stamp}})
    pv.setSurfaceProvider(surface.surfaceProvider)
    camera=try{p.bindToLifecycle(owner,selector,pv,cap,vc,analysis)}catch(analysisError:Exception){analysis.clearAnalyzer();p.unbindAll();pv.setSurfaceProvider(surface.surfaceProvider);p.bindToLifecycle(owner,selector,pv,cap,vc)}
    photo=cap;video=vc
    camera?.cameraControl?.setZoomRatio(zoom)
    opened=true;recoveryAttempts=0;status="Camera ID $id active"
   }catch(e:Exception){
    p.unbindAll();camera=null;photo=null;video=null
    recoveryAttempts=attempt+1
    status="Camera open attempt ${attempt+1}/2 failed: ${e.message}"
   }
  }
 }
 if(!opened)status="Camera ID $id could not start after 2 attempts. Tap Recover camera or try another camera ID."
}
 LaunchedEffect(camera){if(camera!=null){while(true){delay(1500);val now=android.os.SystemClock.elapsedRealtime();if(lastFrameAt==0L||now-lastFrameAt>2500L)previewHealth="No preview frames received";}}}
  LaunchedEffect(recOn,mode){
   if(recOn&&mode=="SLOW_MO"){
    val startedAt=android.os.SystemClock.elapsedRealtime()
    while(true){recordedMillis=android.os.SystemClock.elapsedRealtime()-startedAt;delay(250)}
   }
  }
  DisposableEffect(mode){
   onDispose{
    if(mode=="SLOW_MO")slowMotionRecorder?.stop()
   }
  }
 LaunchedEffect(zoom,ev,manualEnabled,iso,shutterSeconds,focusDiopters,whiteBalance,selectedFpsRange,videoCapabilities,videoEisEnabled,videoOisEnabled,camera){
 val cam=camera?:return@LaunchedEffect
 cam.cameraControl.setZoomRatio(zoom.coerceAtLeast(1f))
 if(!manualEnabled)cam.cameraControl.setExposureCompensationIndex(ev)
 try{
  val options=CaptureRequestOptions.Builder()
   .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE,whiteBalance)
  if(videoCapabilities.electronicStabilization)options.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,if(videoEisEnabled)CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
  if(videoCapabilities.opticalStabilization)options.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,if(videoOisEnabled)CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
  val requestedFps=selectedFpsRange;if(requestedFps!=null&&!manualEnabled)options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,requestedFps)
  if(manualEnabled){
   options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_OFF)
    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY,iso.toInt())
    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME,(shutterSeconds*1_000_000_000L).toLong().coerceAtLeast(1L))
    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF)
    .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE,focusDiopters)
  }else{
   options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_ON)
    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
  }
  Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options.build())
   .addListener({status=if(manualEnabled)"Pro controls applied (hardware permitting)" else "Automatic exposure and focus"},ContextCompat.getMainExecutor(ctx))
 }catch(e:Exception){status="Camera does not support one or more selected Pro controls"}
}
 fun takePhoto(){
  if(rawCaptureInProgress||captureInProgress)return
  if(selectedPhysicalCameraId!=null){
   val directController=physicalLensController
   if(directController==null){status="Selected physical lens is still opening";return}
   captureInProgress=true
   val started=directController.capturePhoto{uri->
    ContextCompat.getMainExecutor(ctx).execute{
     captureInProgress=false
     if(uri!=null){galleryItems=loadGallery(ctx);status="Physical lens photo saved"}
     else status="Physical lens photo failed or is unsupported"
    }
   }
   if(!started){captureInProgress=false;status="This physical lens does not support JPEG capture"}
   return
  }
  val c=photo?:return;captureInProgress=true;val name="CameraLab_${SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())}.jpg";val v=ContentValues().apply{put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"image/jpeg");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/CameraLab")};val out=ImageCapture.OutputFileOptions.Builder(ctx.contentResolver,MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v).build();c.flashMode=flash;c.takePicture(out,ContextCompat.getMainExecutor(ctx),object:ImageCapture.OnImageSavedCallback{override fun onImageSaved(r:ImageCapture.OutputFileResults){captureInProgress=false;galleryItems=loadGallery(ctx);status="Photo saved in Pictures/CameraLab"};override fun onError(e:ImageCaptureException){captureInProgress=false;status="Photo failed: ${e.message}"}})}
 fun record(){if(rawCaptureInProgress)return;if(recOn){recording?.stop();return};if(recordStarting)return;val v=video?:return;recordStarting=true;val name="CameraLab_${SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())}.mp4";val cv=ContentValues().apply{put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"video/mp4");put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/CameraLab")};var pending=v.output.prepareRecording(ctx,MediaStoreOutputOptions.Builder(ctx.contentResolver,MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build());if(ContextCompat.checkSelfPermission(ctx,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)pending=pending.withAudioEnabled();recording=pending.start(ContextCompat.getMainExecutor(ctx)){e->when(e){is VideoRecordEvent.Start->{recordStarting=false;recOn=true;recPaused=false;recordedMillis=0L;status="Recording video…"};is VideoRecordEvent.Status->{recordedMillis=e.recordingStats.recordedDurationNanos/1_000_000L};is VideoRecordEvent.Pause->{recPaused=true;status="Recording paused"};is VideoRecordEvent.Resume->{recPaused=false;status="Recording resumed"};is VideoRecordEvent.Finalize->{recordStarting=false;recOn=false;recPaused=false;recording=null;galleryItems=loadGallery(ctx);status=if(e.hasError())"Video error ${e.error}" else "Video saved in Movies/CameraLab"}}}}
  fun slowMotionRecord(){
   val active=slowMotionRecorder
   if(active!=null){active.stop();return}
   if(recordStarting)return
   val profile=selectedHighSpeedProfile
   if(profile==null){status="No supported high-speed profile is available for this camera";return}
   val texture=slowMotionTextureView
   if(texture==null||!texture.isAvailable){status="Slow-motion preview is still starting. Try again.";return}
   val id=chosen
   if(id==null){status="No camera selected";return}
   provider?.unbindAll()
   camera=null;photo=null;video=null
   recordStarting=true
   val controller=HighSpeedVideoRecorder(
    ctx,id,texture,profile,
    onStarted={
     recordStarting=false
     recOn=true
     recPaused=false
     recordedMillis=0L
     status="Recording slow motion at ${profile.captureFps} FPS"
    },
    onFinished={uri,error->
     slowMotionRecorder=null
     recordStarting=false
     recOn=false
     recPaused=false
     galleryItems=loadGallery(ctx)
     mode="VIDEO"
     status=if(error==null&&uri!=null)"Slow-motion video saved" else "Slow-motion failed: ${error?: "unknown error"}"
     recoveryToken++
    }
   )
   slowMotionRecorder=controller
   scope.launch{delay(450);controller.start()}
  }
 Box(Modifier.fillMaxSize().background(Color.Black)){
  if(allowed){
   if(selectedPhysicalCameraId!=null&&Build.VERSION.SDK_INT>=28){
    AndroidView(
     factory={TextureView(it).also{v->physicalPreviewView=v}},
     modifier=Modifier.fillMaxSize(),
     update={physicalPreviewView=it}
    )
   }else{
    AndroidView(
     factory={PreviewView(it).also{v->v.scaleType=PreviewView.ScaleType.FILL_CENTER;v.implementationMode=PreviewView.ImplementationMode.COMPATIBLE;previewView=v}},
     modifier=Modifier.fillMaxSize().then(if(mode=="SLOW_MO"&&(recOn||recordStarting))Modifier.alpha(0f)else Modifier).pointerInput(camera,selectedPhysicalCameraId){detectTapGestures{point->if(selectedPhysicalCameraId==null){focusPoint=point;val factory=previewView?.meteringPointFactory;if(factory!=null){val meteringPoint=factory.createPoint(point.x,point.y);camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(meteringPoint).setAutoCancelDuration(3,TimeUnit.SECONDS).build())}}}},
     update={previewView=it}
    )
   }
   if(mode=="SLOW_MO"){
    AndroidView(
     factory={TextureView(it).also{v->slowMotionTextureView=v}},
     modifier=Modifier.fillMaxSize().then(if(recOn||recordStarting)Modifier else Modifier.alpha(0f)),
     update={slowMotionTextureView=it}
    )
   }
  }else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("Camera permission needed",color=Color.White)}
 if(gridOn)Canvas(Modifier.fillMaxSize()){for(i in 1..2){val x=size.width*i/3f;val y=size.height*i/3f;drawLine(Color.White.copy(alpha=.5f),Offset(x,0f),Offset(x,size.height),1.dp.toPx());drawLine(Color.White.copy(alpha=.5f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())}}
 focusPoint?.let{p->Canvas(Modifier.fillMaxSize()){drawCircle(Mint,22.dp.toPx(),p,style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))}}
 Box(Modifier.fillMaxWidth().align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars).padding(horizontal=10.dp,vertical=8.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xDD071521)).border(1.dp,Mint.copy(alpha=.28f),RoundedCornerShape(18.dp)).padding(horizontal=14.dp,vertical=12.dp)){
  Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("CAMERALAB",color=Color.White,fontSize=17.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp);Text(if(recOn)"● RECORDING" else status,color=if(recOn)Color.Red else Muted,fontSize=9.sp,maxLines=1)};Text(if(recOn)String.format(Locale.US,"%02d:%02d",recordedMillis/60000,(recordedMillis/1000)%60) else "LIVE",color=if(recOn)Color.Red else Mint,fontSize=11.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(end=5.dp));if(recOn&&mode=="VIDEO")Text(if(recPaused)"▶" else "Ⅱ",color=Color.White,fontSize=19.sp,modifier=Modifier.padding(horizontal=5.dp).clickable{if(recPaused)recording?.resume()else recording?.pause()});Text("▦",color=if(gridOn)Mint else Color.White,fontSize=20.sp,modifier=Modifier.padding(horizontal=5.dp).clickable{gridOn=!gridOn});Text("◷",color=if(photoTimer>0)Mint else Color.White,fontSize=20.sp,modifier=Modifier.padding(horizontal=5.dp).clickable{photoTimer=when(photoTimer){0->3;3->5;5->10;else->0}});Text("⚡",color=if(flash==ImageCapture.FLASH_MODE_OFF)Color.White else Mint,fontSize=19.sp,modifier=Modifier.padding(horizontal=5.dp).clickable{flash=when(flash){ImageCapture.FLASH_MODE_OFF->ImageCapture.FLASH_MODE_AUTO;ImageCapture.FLASH_MODE_AUTO->ImageCapture.FLASH_MODE_ON;else->ImageCapture.FLASH_MODE_OFF}});Text("↻",color=Color.White,fontSize=24.sp,modifier=Modifier.clickable{val currentFacing=lenses.firstOrNull{it.id==chosen&&it.physicalCameraId==selectedPhysicalCameraId}?.facing?:CameraSelector.LENS_FACING_BACK;val target=if(currentFacing==CameraSelector.LENS_FACING_FRONT)CameraSelector.LENS_FACING_BACK else CameraSelector.LENS_FACING_FRONT;val next=lenses.firstOrNull{it.facing==target&&it.physicalCameraId==null&&it.cameraXAvailable};if(next!=null){chosen=next.id;selectedPhysicalCameraId=null;mode="PHOTO";status="Switching camera"}else status="No camera found"})}
 }
 Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal=8.dp,vertical=8.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xF2050D17)).border(1.dp,Mint.copy(alpha=.24f),RoundedCornerShape(24.dp)).padding(horizontal=16.dp,vertical=14.dp),horizontalAlignment=Alignment.CenterHorizontally){
  if(mode!="SLOW_MO"&&selectedPhysicalCameraId==null){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){listOf(1f,2f,3f).forEach{z->Box(Modifier.padding(horizontal=8.dp).size(42.dp).clip(CircleShape).background(if(kotlin.math.abs(zoom-z)<.1f)Color(0xFF16443F)else Color(0xFF26313A)).clickable{zoom=z},contentAlignment=Alignment.Center){Text("${z}x",color=if(kotlin.math.abs(zoom-z)<.1f)Mint else Color.White,fontSize=12.sp,fontWeight=FontWeight.Bold)}}}} else if(selectedPhysicalCameraId!=null){Text("DIRECT PHYSICAL LENS PREVIEW",color=Mint,fontSize=10.sp,fontWeight=FontWeight.Bold)}
  Spacer(Modifier.height(10.dp))
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
   Text(if(selectedPhysicalCameraId!=null)"DIRECT" else if(mode=="SLOW_MO")"${selectedHighSpeedProfile?.captureFps ?: "SLOW"} FPS" else "⚡",color=if(mode=="SLOW_MO")Mint else if(flash==ImageCapture.FLASH_MODE_OFF)Muted else Mint,fontSize=if(mode=="SLOW_MO")10.sp else 22.sp,modifier=if(mode=="SLOW_MO"||selectedPhysicalCameraId!=null)Modifier else Modifier.clickable{flash=when(flash){ImageCapture.FLASH_MODE_OFF->ImageCapture.FLASH_MODE_AUTO;ImageCapture.FLASH_MODE_AUTO->ImageCapture.FLASH_MODE_ON;else->ImageCapture.FLASH_MODE_OFF}})
   Text(if(selectedPhysicalCameraId!=null)"PHOTO ONLY" else when(mode){"PHOTO"->"PHOTO";"VIDEO"->"VIDEO";else->"SLOW MO"},color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold,modifier=Modifier.clip(RoundedCornerShape(20.dp)).background(Card)
     .then(if(selectedPhysicalCameraId==null)Modifier.clickable{
      if(!recOn&&!recordStarting){
       mode=when(mode){"PHOTO"->"VIDEO";"VIDEO"->if(highSpeedProfiles.isNotEmpty())"SLOW_MO" else {status="No high-speed recording profile is supported by this camera";"PHOTO"};else->"PHOTO"}
      }
     }else Modifier).padding(horizontal=14.dp,vertical=8.dp))
   Button(
    enabled=if(selectedPhysicalCameraId!=null)mode=="PHOTO"&&!captureInProgress else if(mode=="PHOTO")!captureInProgress&&!rawCaptureInProgress else if(mode=="SLOW_MO")!recordStarting&&highSpeedProfiles.isNotEmpty() else !recordStarting,
    onClick={
     when(mode){
      "PHOTO"->{if(photoTimer==0)takePhoto()else scope.launch{if(captureInProgress)return@launch;captureInProgress=true;for(t in photoTimer downTo 1){timerCountdown=t;delay(1000)};timerCountdown=0;captureInProgress=false;takePhoto()}}
      "SLOW_MO"->slowMotionRecord()
      else->record()
     }
    },
    shape=CircleShape,
    modifier=Modifier.size(76.dp),
    colors=ButtonDefaults.buttonColors(containerColor=if(mode!="PHOTO"&&recOn)Color(0xFFB3261E)else Color.White),
    contentPadding=PaddingValues(0.dp)
   ){Box(Modifier.size(if(mode!="PHOTO"&&recOn)25.dp else 54.dp).clip(if(mode!="PHOTO"&&recOn)RoundedCornerShape(5.dp)else CircleShape).background(if(mode!="PHOTO"&&recOn)Color.White else Color(0xFFE53935)))}
   Text("⋯",color=Color.White,fontSize=25.sp,modifier=Modifier.clickable{cameraPanel="CONTROLS"})
   Text("▣",color=Color.White,fontSize=23.sp,modifier=Modifier.clickable{galleryItems=loadGallery(ctx);cameraPanel="GALLERY"})
  }
  Spacer(Modifier.height(10.dp))
  LazyRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically){
    items(lenses.filter{it.cameraXAvailable},key={it.key}){lens->
     val active=chosen==lens.id&&selectedPhysicalCameraId==lens.physicalCameraId
     Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if(active)Color(0xFF123B36)else Card.copy(alpha=.85f)).border(1.dp,if(active)Mint.copy(alpha=.7f)else Color.White.copy(alpha=.12f),RoundedCornerShape(12.dp)).clickable{if(!recOn&&!recordStarting){chosen=lens.id;selectedPhysicalCameraId=lens.physicalCameraId;mode="PHOTO";zoom=1f;if(lens.physicalCameraId!=null)previewView=null else physicalPreviewView=null;status=if(lens.physicalCameraId!=null)"Opening dedicated ${lens.name} preview…" else "Opening ${lens.name} camera…"}}.padding(horizontal=11.dp,vertical=8.dp)){
      Text(lens.name,color=if(active)Mint else Color.White,fontSize=10.sp,fontWeight=FontWeight.Bold,maxLines=1)
      Text(if(lens.physicalCameraId!=null)"DIRECT • ${lens.focal}" else "AUTO • ${lens.focal}",color=Muted,fontSize=8.sp,maxLines=1)
     }
    }
    item{Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Card.copy(alpha=.72f)).border(1.dp,Color.White.copy(alpha=.12f),RoundedCornerShape(12.dp)).clickable{cameraPanel="CONTROLS"}.padding(horizontal=12.dp,vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally){Text("ALL",color=Mint,fontSize=10.sp,fontWeight=FontWeight.Bold);Text("${lenses.size}",color=Muted,fontSize=8.sp)}}
   }
 }
 if(cameraPanel!=null){
  Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable{cameraPanel=null})
  Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.84f).windowInsetsPadding(WindowInsets.navigationBars).clip(RoundedCornerShape(topStart=24.dp,topEnd=24.dp)).background(Bg).border(1.dp,Mint.copy(alpha=.28f),RoundedCornerShape(topStart=24.dp,topEnd=24.dp)).verticalScroll(rememberScrollState()).padding(18.dp)){
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(when(cameraPanel){"GALLERY"->"YOUR CAPTURES";"DIAGNOSTICS"->"CAMERA DIAGNOSTICS";else->"CAMERA CONTROLS"},color=Color.White,fontSize=17.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Text("✕",color=Muted,fontSize=22.sp,modifier=Modifier.clickable{cameraPanel=null})}
   Spacer(Modifier.height(12.dp))
   when(cameraPanel){
    "GALLERY"->{
      Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
       Text("${galleryItems.size} saved items",color=Muted,fontSize=11.sp,modifier=Modifier.weight(1f))
       TextButton(onClick={galleryItems=loadGallery(ctx)}){Text("Refresh")}
      }
      if(galleryItems.isEmpty())Text("Your CameraLab photos and videos will appear here.",color=Muted,fontSize=12.sp)
      galleryItems.forEachIndexed{index,item->
       Row(
        Modifier.fillMaxWidth().padding(vertical=5.dp).clip(RoundedCornerShape(12.dp))
         .background(Card).border(1.dp,Color.White.copy(alpha=.08f),RoundedCornerShape(12.dp))
         .clickable{galleryViewerIndex=index}.padding(10.dp),
        verticalAlignment=Alignment.CenterVertically
       ){
        GalleryThumbnail(item)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)){
         Text("${item.kind} • ${item.name}",color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold,maxLines=2)
         Text("${item.size/1024} KB • ${SimpleDateFormat("dd MMM yyyy HH:mm",Locale.US).format(Date(item.date*1000))}",color=Muted,fontSize=9.sp)
         Text(if(item.kind=="PHOTO")"IMAGE" else "VIDEO",color=Mint,fontSize=8.sp,fontWeight=FontWeight.Bold)
        }
        TextButton(onClick={galleryViewerIndex=index}){Text("View")}
       }
      }
     }
    "DIAGNOSTICS"->{Text("PREVIEW HEALTH",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold);Text(previewHealth,color=Color.White,fontSize=12.sp);TextButton(onClick={recoveryToken++;status="Releasing camera and retrying…";focusPoint=null}){Text("Recover camera")};TextButton(onClick={diagnosticText=diagnoseCamera(ctx,selectedPhysicalCameraId?:chosen)}){Text("Run selected-camera test")};if(diagnosticText.isNotEmpty())Text(diagnosticText,color=Color.White,fontSize=10.sp,lineHeight=15.sp);Text("${sensorInventory.size} Android camera and physical sensor entries",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold);sensorInventory.forEach{sensor->Column(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(RoundedCornerShape(10.dp)).background(Card).padding(10.dp)){Text("${sensor.kind} • ${sensor.facing} • ID ${sensor.id}",color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold);Text("Focal ${sensor.focal} • Pixels ${sensor.pixels} • Hardware ${sensor.hardware}",color=Muted,fontSize=9.sp);Text("Flash ${sensor.flash} • AF ${sensor.autofocus} • ${sensor.capabilities}",color=Muted,fontSize=9.sp);Text(if(sensor.rawSupported)"RAW supported" else "RAW not reported",color=if(sensor.rawSupported)Mint else Muted,fontSize=9.sp)}}}
    else->{
     Text("CAMERA INVENTORY",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold)
     Text("Select a camera ID or a Camera2 physical lens. Physical lens options open through their parent logical camera and a dedicated physical output stream.",color=Muted,fontSize=10.sp,lineHeight=14.sp)
     Row(verticalAlignment=Alignment.CenterVertically){Text("CAMERA DEVICES",color=Color.White,fontSize=10.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Text("${lenses.size} detected",color=Muted,fontSize=9.sp)}
     lenses.forEachIndexed{index,l->
      val facingLabel=when(l.facing){CameraSelector.LENS_FACING_FRONT->"FRONT";CameraSelector.LENS_FACING_BACK->"REAR";else->"EXTERNAL"}
      val isSelected=chosen==l.id&&selectedPhysicalCameraId==l.physicalCameraId
      Column(
       Modifier.fillMaxWidth().padding(vertical=4.dp).clip(RoundedCornerShape(14.dp))
        .background(if(isSelected)Color(0xFF102B2A) else Card)
        .border(1.dp,if(isSelected)Mint.copy(alpha=.65f) else Color.White.copy(alpha=.12f),RoundedCornerShape(14.dp))
        .clickable{if(l.cameraXAvailable){chosen=l.id;selectedPhysicalCameraId=l.physicalCameraId;cameraPanel=null;mode="PHOTO";if(l.physicalCameraId!=null)previewView=null else physicalPreviewView=null;status=if(l.physicalCameraId!=null)"Opening dedicated ${l.name} preview…" else "Opening ${l.name} camera…"}else status="Camera ID ${l.id} is not independently selectable"}
        .padding(12.dp)
      ){
       Row(verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
         Text("CAMERA ${index+1}  •  $facingLabel",color=if(isSelected)Mint else Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold)
         Text(l.name,color=Color.White,fontSize=11.sp)
        }
        Text(if(isSelected)"ACTIVE" else if(l.cameraXAvailable)"SELECT" else "INFO ONLY",color=if(isSelected)Mint else Muted,fontSize=9.sp,fontWeight=FontWeight.Bold)
       }
       Spacer(Modifier.height(5.dp))
       Text(if(l.physicalCameraId!=null)"Physical ID ${l.physicalCameraId} • Parent ${l.id}" else "Camera ID ${l.id} • ${l.focal}",color=Muted,fontSize=9.sp)
       Text(if(l.physicalCameraId!=null)"Direct Camera2 preview routed to this physical sensor" else "Independent CameraX camera ID",color=Mint,fontSize=9.sp)
      }
     }
     val physicalSensors=sensorInventory.filter{it.kind=="Physical sensor"}
     if(physicalSensors.isNotEmpty()){
      Divider(color=Card)
      Row(verticalAlignment=Alignment.CenterVertically){Text("PHYSICAL SENSORS",color=Color.White,fontSize=10.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Text("${physicalSensors.size} reported",color=Muted,fontSize=9.sp)}
      Text("These sensors are exposed inside a logical camera. Android does not necessarily allow each one to be opened as a separate camera.",color=Muted,fontSize=10.sp,lineHeight=14.sp)
      physicalSensors.forEachIndexed{index,sensor->
       Column(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(RoundedCornerShape(12.dp)).background(Card).border(1.dp,Color.White.copy(alpha=.12f),RoundedCornerShape(12.dp)).padding(11.dp)){
        Text("SENSOR ${index+1}  •  ${sensor.facing}",color=Mint,fontSize=10.sp,fontWeight=FontWeight.Bold)
        Text("Physical ID ${sensor.id}",color=Color.White,fontSize=10.sp)
        Text("Parent logical camera: ${sensor.parentCameraId ?: "Not reported"}",color=Muted,fontSize=9.sp)
        Text("Focal ${sensor.focal}  •  Pixels ${sensor.pixels}",color=Muted,fontSize=9.sp)
       }
      }
     }
     if(selectedPhysicalCameraId!=null){
      Text("DIRECT PHYSICAL LENS",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold)
      Text("This preview is routed directly to the selected physical sensor through Camera2. This mode currently supports live preview and JPEG photo capture only. Video, zoom, flash, RAW, and manual controls are not available in this direct-lens session.",color=Muted,fontSize=10.sp,lineHeight=15.sp)
      TextButton(onClick={cameraPanel="DIAGNOSTICS"}){Text("Open camera diagnostics")}
     }else{
     Divider(color=Card)
     Text("ZOOM  ${"%.1f".format(zoom)}x",color=Color.White,fontSize=11.sp);Slider(value=zoom,onValueChange={zoom=it},valueRange=1f..8f)
     Row(verticalAlignment=Alignment.CenterVertically){Text("Exposure  ${ev} EV",color=Color.White,modifier=Modifier.weight(1f));TextButton(onClick={ev=0}){Text("Reset")}};Slider(value=ev.toFloat(),onValueChange={ev=it.toInt()},valueRange=-3f..3f,steps=5)
     Row(verticalAlignment=Alignment.CenterVertically){Text("Grid",color=Color.White,modifier=Modifier.weight(1f));Switch(checked=gridOn,onCheckedChange={gridOn=it})}
     Text("PHOTO",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold)
     Row(verticalAlignment=Alignment.CenterVertically){Text("Resolution",color=Muted,modifier=Modifier.weight(1f));listOf("4 MP","8 MP","12 MP").forEach{v->FilterChip(selected=photoResolution==v,onClick={if(!recOn&&!captureInProgress)photoResolution=v},enabled=!recOn&&!captureInProgress,label={Text(v,fontSize=9.sp)})}}
     Row(verticalAlignment=Alignment.CenterVertically){Text("Aspect ratio",color=Muted,modifier=Modifier.weight(1f));listOf("4:3","16:9","1:1").forEach{v->FilterChip(selected=photoAspect==v,onClick={if(!recOn&&!captureInProgress)photoAspect=v},enabled=!recOn&&!captureInProgress,label={Text(v,fontSize=9.sp)})}}
     Row(verticalAlignment=Alignment.CenterVertically){Text("Timer",color=Muted,modifier=Modifier.weight(1f));listOf(0,3,5,10).forEach{v->FilterChip(selected=photoTimer==v,onClick={photoTimer=v},enabled=!captureInProgress,label={Text(if(v==0)"Off" else "${v}s",fontSize=9.sp)})}}
     Row(verticalAlignment=Alignment.CenterVertically){Text("RAW / DNG",color=Color.White,modifier=Modifier.weight(1f));Text(if(selectedPhysicalCameraId==null&&sensorInventory.firstOrNull{it.id==chosen}?.rawSupported==true)"Supported" else "Unavailable",color=if(selectedPhysicalCameraId==null&&sensorInventory.firstOrNull{it.id==chosen}?.rawSupported==true)Mint else Muted,fontSize=9.sp);OutlinedButton(enabled=selectedPhysicalCameraId==null&&mode=="PHOTO"&&sensorInventory.firstOrNull{it.id==chosen}?.rawSupported==true&&!rawCaptureInProgress&&!captureInProgress&&!recOn&&!recordStarting&&chosen!=null,onClick={val rawCameraId=chosen;if(rawCameraId!=null)scope.launch{rawCaptureInProgress=true;captureInProgress=true;try{provider?.unbindAll();camera=null;photo=null;video=null;delay(500);withTimeout(30_000){RawDngCapture.capture(ctx,rawCameraId)};galleryItems=loadGallery(ctx);status="DNG saved"}catch(e:Exception){status="RAW capture unavailable: ${e.message?: "unknown error"}"}finally{rawCaptureInProgress=false;captureInProgress=false;recoveryToken++}}}){Text("Capture DNG")}}
     Divider(color=Card)
     Text("VIDEO",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold)
     Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){listOf("SD" to Quality.SD,"HD" to Quality.HD,"FHD" to Quality.FHD,"UHD" to Quality.UHD).forEach{(label,q)->FilterChip(selected=selectedQuality==q,onClick={if(!recOn)selectedQuality=q},enabled=!recOn,label={Text(label,fontSize=9.sp)})}}
     Text("Frame rate",color=Color.White,fontSize=11.sp);LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){item{FilterChip(selected=selectedFpsRange==null,onClick={selectedFpsRange=null},enabled=!recOn,label={Text("Auto")})};items(videoCapabilities.fpsRanges){range->FilterChip(selected=selectedFpsRange==range,onClick={selectedFpsRange=range},enabled=!recOn,label={Text("${range.lower}–${range.upper}")})}}
     Spacer(Modifier.height(8.dp))
     Text("SLOW-MOTION PROFILES",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold)
     if(highSpeedProfiles.isEmpty())Text("No constrained high-speed modes are reported by this camera.",color=Muted,fontSize=10.sp)
     LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){items(highSpeedProfiles){profile->FilterChip(selected=selectedHighSpeedProfile==profile,onClick={if(!recOn&&!recordStarting)selectedHighSpeedProfile=profile},enabled=!recOn&&!recordStarting,label={Text(profile.label,fontSize=9.sp)})}}
     Text("Slow motion records without audio. Only Camera2-advertised size/FPS combinations are selectable.",color=Muted,fontSize=9.sp,lineHeight=13.sp)
     Row(verticalAlignment=Alignment.CenterVertically){Text("Electronic stabilization",color=Color.White,modifier=Modifier.weight(1f),fontSize=11.sp);Switch(checked=videoEisEnabled,onCheckedChange={videoEisEnabled=it},enabled=videoCapabilities.electronicStabilization&&!recOn)}
     Row(verticalAlignment=Alignment.CenterVertically){Text("Optical stabilization",color=Color.White,modifier=Modifier.weight(1f),fontSize=11.sp);Switch(checked=videoOisEnabled,onCheckedChange={videoOisEnabled=it},enabled=videoCapabilities.opticalStabilization&&!recOn)}
     Divider(color=Card)
     Row(verticalAlignment=Alignment.CenterVertically){Text("Pro manual controls",color=Color.White,modifier=Modifier.weight(1f));Switch(checked=manualEnabled,onCheckedChange={manualEnabled=it})}
     if(manualEnabled){Text("ISO ${iso.toInt()}",color=Color.White,fontSize=11.sp);Slider(value=iso,onValueChange={iso=it},valueRange=50f..3200f,steps=62);Text("Shutter 1/${(1f/shutterSeconds).toInt().coerceAtLeast(2)} sec",color=Color.White,fontSize=11.sp);Slider(value=shutterSeconds,onValueChange={shutterSeconds=it},valueRange=.000125f..0.5f);Text("Focus ${"%.2f".format(focusDiopters)} D",color=Color.White,fontSize=11.sp);Slider(value=focusDiopters,onValueChange={focusDiopters=it},valueRange=0f..10f)}
     Text("White balance",color=Color.White,fontSize=11.sp);Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){listOf("Auto" to CaptureRequest.CONTROL_AWB_MODE_AUTO,"Daylight" to CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,"Cloudy" to CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,"Tungsten" to CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT).forEach{(label,value)->FilterChip(selected=whiteBalance==value,onClick={whiteBalance=value},label={Text(label,fontSize=9.sp)})}}
     TextButton(onClick={cameraPanel="DIAGNOSTICS"}){Text("Open camera diagnostics")}
     }
    }
   }
  }
 }
 if(galleryViewerIndex in galleryItems.indices){GalleryMediaViewer(galleryItems,galleryViewerIndex,{galleryViewerIndex=it}){galleryViewerIndex=-1}}
}
}
private fun rearName(f:List<Float>):String{if(f.isEmpty())return "Rear camera";val lo=f.minOrNull()?:return "Rear camera";val hi=f.maxOrNull()?:lo;return when{hi/lo>=1.7f&&lo<=3f->"Rear multi-focal";lo<=2f->"Ultra-wide (possible)";hi>=6f->"Telephoto (possible)";else->"Rear main"}}
