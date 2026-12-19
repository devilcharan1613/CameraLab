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
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import android.database.Cursor

private val Bg=Color(0xFF050D17); private val Card=Color(0xFF101F2E); private val Mint=Color(0xFF48E0C1); private val Muted=Color(0xFF9BB0C1)
private data class Lens(val id:String,val name:String,val facing:Int,val focal:String,val cameraXAvailable:Boolean)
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
  try{val selection=if(Build.VERSION.SDK_INT>=29)"${MediaStore.MediaColumns.RELATIVE_PATH} = ?" else "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?";val selectionArgs=if(Build.VERSION.SDK_INT>=29)arrayOf(relativePath)else arrayOf("CameraLab_%");resolver.query(collection,projection,selection,selectionArgs,"${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use{c->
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
 val allIds=linkedSetOf<String>().apply{addAll(manager.cameraIdList);addAll(cameraXIds)}
 return allIds.map{id->
  try{
   val c=manager.getCameraCharacteristics(id)
   val facing=c.get(CameraCharacteristics.LENS_FACING)?:CameraSelector.LENS_FACING_BACK
   val focalLengths=c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()?:emptyList()
   Lens(
    id,
    when(facing){
     CameraSelector.LENS_FACING_FRONT->"Front camera"
     CameraSelector.LENS_FACING_BACK->rearName(focalLengths)
     else->"External camera"
    },
    facing,
    focalLengths.joinToString{ "%.1fmm".format(it) }.ifEmpty{"Focal length unavailable"},
    id in cameraXIds
   )
  }catch(_:Exception){
   Lens(id,"Camera ID",CameraSelector.LENS_FACING_BACK,"Metadata unavailable",id in cameraXIds)
  }
 }.sortedWith(compareBy<Lens>({it.facing!=CameraSelector.LENS_FACING_FRONT},{it.name},{it.id}))
}

class MainActivity:ComponentActivity(){
 private var allowed by mutableStateOf(false)
 private val ask=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ allowed=it[Manifest.permission.CAMERA]==true }
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);allowed=ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED
 setContent{MaterialTheme(colorScheme=darkColorScheme(primary=Mint,background=Bg,surface=Card,onPrimary=Bg)){CameraScreen(allowed){ask.launch(arrayOf(Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO))}}}
 if(!allowed)ask.launch(arrayOf(Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO))}
}

@Composable private fun CameraScreen(allowed:Boolean,ask:()->Unit){
 val ctx=androidx.compose.ui.platform.LocalContext.current; val owner=LocalLifecycleOwner.current; val analysisExecutor=remember{java.util.concurrent.Executors.newSingleThreadExecutor()}; DisposableEffect(Unit){onDispose{analysisExecutor.shutdown()}}
 var provider by remember{mutableStateOf<ProcessCameraProvider?>(null)}; var previewView by remember{mutableStateOf<PreviewView?>(null)}
 var lenses by remember{mutableStateOf<List<Lens>>(emptyList())}; var sensorInventory by remember{mutableStateOf<List<SensorInfo>>(emptyList())}; var chosen by remember{mutableStateOf<String?>(null)}
 var previewHealth by remember{mutableStateOf("Waiting for preview frames")}; var lastFrameAt by remember{mutableLongStateOf(0L)}; var analysisEnabled by remember{mutableStateOf(true)}; var recoveryToken by remember{mutableIntStateOf(0)}; var recoveryAttempts by remember{mutableIntStateOf(0)}; var camera by remember{mutableStateOf<Camera?>(null)}; var photo by remember{mutableStateOf<ImageCapture?>(null)}; var video by remember{mutableStateOf<VideoCapture<Recorder>?>(null)}
 var mode by remember{mutableStateOf("PHOTO")}; var photoResolution by remember{mutableStateOf("12 MP")}; var photoAspect by remember{mutableStateOf("4:3")}; var photoTimer by remember{mutableIntStateOf(0)}; var timerCountdown by remember{mutableIntStateOf(0)}; var captureInProgress by remember{mutableStateOf(false)}; var rawCaptureInProgress by remember{mutableStateOf(false)}; val scope=rememberCoroutineScope(); var flash by remember{mutableIntStateOf(ImageCapture.FLASH_MODE_OFF)}; var zoom by remember{mutableFloatStateOf(1f)}; var ev by remember{mutableIntStateOf(0)}
 var recording by remember{mutableStateOf<Recording?>(null)}; var recordStarting by remember{mutableStateOf(false)}; var recOn by remember{mutableStateOf(false)}; var recPaused by remember{mutableStateOf(false)}; var recordedMillis by remember{mutableLongStateOf(0L)}; var selectedQuality by remember{mutableStateOf(Quality.FHD)}; var galleryItems by remember{mutableStateOf<List<GalleryItem>>(emptyList())}; var diagnosticText by remember{mutableStateOf("")}; var status by remember{mutableStateOf("Initializing camera")}; var gridOn by remember{mutableStateOf(false)}; var focusPoint by remember{mutableStateOf<Offset?>(null)}; var manualEnabled by remember{mutableStateOf(false)}; var iso by remember{mutableFloatStateOf(200f)}; var shutterSeconds by remember{mutableFloatStateOf(1f/100f)}; var focusDiopters by remember{mutableFloatStateOf(0f)}; var whiteBalance by remember{mutableIntStateOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)}; var videoCapabilities by remember{mutableStateOf(VideoCaptureCapabilities(emptyList(),false,false))}; var selectedFpsRange by remember{mutableStateOf<Range<Int>?>(null)}; var videoEisEnabled by remember{mutableStateOf(false)}; var videoOisEnabled by remember{mutableStateOf(false)}
 LaunchedEffect(chosen){try{videoCapabilities=scanVideoCaptureCapabilities(ctx,chosen);selectedFpsRange=null;videoEisEnabled=false;videoOisEnabled=false}catch(e:Exception){videoCapabilities=VideoCaptureCapabilities(emptyList(),false,false);selectedFpsRange=null;videoEisEnabled=false;videoOisEnabled=false;status="Video capabilities unavailable: ${e.message}"}}
 LaunchedEffect(allowed){if(allowed){try{sensorInventory=scanCameraSensors(ctx)}catch(e:Exception){status="Sensor scan failed: ${e.message}"};val f=ProcessCameraProvider.getInstance(ctx);f.addListener({try{val p=f.get();provider=p;val cameraXIds=p.availableCameraInfos.mapNotNull{ci->try{Camera2CameraInfo.from(ci).cameraId}catch(_:Exception){null}}.toSet();lenses=scanCameraLenses(ctx,cameraXIds);chosen=chosen?.takeIf{id->lenses.any{it.id==id&&it.cameraXAvailable}}?:lenses.firstOrNull{it.cameraXAvailable}?.id;status="Ready • ${lenses.size} Android camera IDs • ${lenses.count{it.cameraXAvailable}} CameraX selectable"}catch(e:Exception){status=e.message?: "Camera error"}},ContextCompat.getMainExecutor(ctx))}}
 LaunchedEffect(provider,chosen,previewView,allowed,selectedQuality,photoResolution,photoAspect,recoveryToken,rawCaptureInProgress){
 val p=provider?:return@LaunchedEffect
 if(rawCaptureInProgress){p.unbindAll();camera=null;photo=null;video=null;status="Camera2 RAW capture in progress";return@LaunchedEffect}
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
 LaunchedEffect(zoom,ev,manualEnabled,iso,shutterSeconds,focusDiopters,whiteBalance,selectedFpsRange,videoCapabilities,videoEisEnabled,videoOisEnabled,camera){
 val cam=camera?:return@LaunchedEffect
 cam.cameraControl.setZoomRatio(zoom.coerceAtLeast(1f))
 if(!manualEnabled)cam.cameraControl.setExposureCompensationIndex(ev)
 try{
  val options=CaptureRequestOptions.Builder()
   .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE,whiteBalance)
  if(videoCapabilities.electronicStabilization)options.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,if(videoEisEnabled)CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
  if(videoCapabilities.opticalStabilization)options.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,if(videoOisEnabled)CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
  if(selectedFpsRange!=null&&!manualEnabled)options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,selectedFpsRange)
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
 fun takePhoto(){if(rawCaptureInProgress)return;val c=photo?:return;if(captureInProgress)return;captureInProgress=true;val name="CameraLab_${SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())}.jpg";val v=ContentValues().apply{put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"image/jpeg");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/CameraLab")};val out=ImageCapture.OutputFileOptions.Builder(ctx.contentResolver,MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v).build();c.flashMode=flash;c.takePicture(out,ContextCompat.getMainExecutor(ctx),object:ImageCapture.OnImageSavedCallback{override fun onImageSaved(r:ImageCapture.OutputFileResults){captureInProgress=false;galleryItems=loadGallery(ctx);status="Photo saved in Pictures/CameraLab"};override fun onError(e:ImageCaptureException){captureInProgress=false;status="Photo failed: ${e.message}"}})}
 fun record(){if(rawCaptureInProgress)return;if(recOn){recording?.stop();return};if(recordStarting)return;val v=video?:return;recordStarting=true;val name="CameraLab_${SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())}.mp4";val cv=ContentValues().apply{put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"video/mp4");put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/CameraLab")};var pending=v.output.prepareRecording(ctx,MediaStoreOutputOptions.Builder(ctx.contentResolver,MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build());if(ContextCompat.checkSelfPermission(ctx,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)pending=pending.withAudioEnabled();recording=pending.start(ContextCompat.getMainExecutor(ctx)){e->when(e){is VideoRecordEvent.Start->{recordStarting=false;recOn=true;recPaused=false;recordedMillis=0L;status="Recording video…"};is VideoRecordEvent.Status->{recordedMillis=e.recordingStats.recordedDurationNanos/1_000_000L};is VideoRecordEvent.Pause->{recPaused=true;status="Recording paused"};is VideoRecordEvent.Resume->{recPaused=false;status="Recording resumed"};is VideoRecordEvent.Finalize->{recordStarting=false;recOn=false;recPaused=false;recording=null;galleryItems=loadGallery(ctx);status=if(e.hasError())"Video error ${e.error}" else "Video saved in Movies/CameraLab"}}}}
 Column(Modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(14.dp)){
 Row(verticalAlignment=Alignment.CenterVertically){Text("◉",fontSize=32.sp,color=Mint);Spacer(Modifier.width(10.dp));Column(Modifier.weight(1f)){Text("CameraLab",fontSize=24.sp,color=Color.White,fontWeight=FontWeight.Bold);Text("Manual camera • OnePlus 10R",fontSize=11.sp,color=Muted)};Text("2.5.0",color=Mint)}
 Spacer(Modifier.height(12.dp))
 Box(Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(22.dp)).background(Color.Black).pointerInput(camera,previewView){detectTapGestures{pos->val pv=previewView;val cam=camera;if(pv!=null&&cam!=null){focusPoint=pos;val point=pv.meteringPointFactory.createPoint(pos.x,pos.y);val action=FocusMeteringAction.Builder(point).setAutoCancelDuration(3,java.util.concurrent.TimeUnit.SECONDS).build();cam.cameraControl.startFocusAndMetering(action).addListener({status="Tap focus applied"},ContextCompat.getMainExecutor(ctx))}}},contentAlignment=Alignment.Center){
 if(allowed)AndroidView(factory={PreviewView(it).also{v->v.scaleType=PreviewView.ScaleType.FILL_CENTER;previewView=v}},modifier=Modifier.fillMaxSize(),update={previewView=it}) else Text("Camera permission needed",color=Color.White)
 if(gridOn)Canvas(Modifier.fillMaxSize()){for(i in 1..2){val x=size.width*i/3f;val y=size.height*i/3f;drawLine(Color.White.copy(alpha=.55f),Offset(x,0f),Offset(x,size.height),1.dp.toPx());drawLine(Color.White.copy(alpha=.55f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())}}
 Text(if(recOn)"● REC" else "LIVE",color=if(recOn)Color.Red else Mint,modifier=Modifier.align(Alignment.TopStart).padding(12.dp).background(Color(0x99000000),RoundedCornerShape(20.dp)).padding(8.dp),fontSize=11.sp)
 Text("↻",color=Color.White,fontSize=23.sp,modifier=Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color(0x99000000),CircleShape).clickable{val target=if(lenses.firstOrNull{it.id==chosen}?.facing==CameraSelector.LENS_FACING_FRONT)CameraSelector.LENS_FACING_BACK else CameraSelector.LENS_FACING_FRONT;val next=lenses.firstOrNull{it.facing==target&&it.cameraXAvailable};if(next!=null){chosen=next.id;status="Switching to ${next.name}"}else status="No camera found for this direction"}.padding(horizontal=12.dp,vertical=5.dp))
 focusPoint?.let{p->Canvas(Modifier.fillMaxSize()){drawCircle(Mint,22.dp.toPx(),p,style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))}}
 }
 Spacer(Modifier.height(10.dp))
 Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center){listOf("PHOTO","VIDEO").forEach{m->Text(m,color=if(mode==m)Mint else Muted,modifier=Modifier.padding(5.dp).clip(RoundedCornerShape(20.dp)).background(if(mode==m)Color(0xFF16443F)else Card).clickable{mode=m}.padding(horizontal=25.dp,vertical=10.dp),fontWeight=FontWeight.Bold)}}
 Spacer(Modifier.height(12.dp));Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("SELECT LENS",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp,modifier=Modifier.weight(1f));TextButton(onClick={try{sensorInventory=scanCameraSensors(ctx);val cameraXIds=provider?.availableCameraInfos?.mapNotNull{ci->try{Camera2CameraInfo.from(ci).cameraId}catch(_:Exception){null}}?.toSet()?:emptySet();lenses=scanCameraLenses(ctx,cameraXIds);chosen=chosen?.takeIf{id->lenses.any{it.id==id&&it.cameraXAvailable}}?:lenses.firstOrNull{it.cameraXAvailable}?.id;status="Rescan complete • ${sensorInventory.size} sensors • ${lenses.count{it.cameraXAvailable}} selectable"}catch(e:Exception){status="Camera rescan failed: ${e.message}"}}){Text("Rescan")}}
 LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){items(lenses){l->val active=chosen==l.id;Column(Modifier.clip(RoundedCornerShape(13.dp)).background(if(active)Color(0xFF16443F)else Card).border(1.dp,if(active)Mint else if(l.cameraXAvailable)Color.Transparent else Muted.copy(alpha=.35f),RoundedCornerShape(13.dp)).clickable{if(l.cameraXAvailable){chosen=l.id;status="Selected ${l.name} • ID ${l.id}"}else status="Android reports camera ID ${l.id}, but CameraX cannot open it independently."}.padding(12.dp)){Text(l.name,color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold);Text("ID ${l.id}",color=Muted,fontSize=9.sp);Text(l.focal,color=Muted,fontSize=9.sp);Text(if(l.cameraXAvailable)"Selectable" else "CameraX unavailable",color=if(l.cameraXAvailable)Mint else Color(0xFFFFC46B),fontSize=9.sp)}}}
 Spacer(Modifier.height(8.dp));Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("ALL DETECTED CAMERA SENSORS",color=Mint,fontWeight=FontWeight.Bold,fontSize=11.sp,modifier=Modifier.weight(1f));Text("${sensorInventory.size} found",color=Muted,fontSize=9.sp)};Text("Android Camera2 reports standalone camera IDs and, where available, hidden physical sensors inside logical cameras. Only IDs marked Selectable can be opened as separate CameraX cameras.",color=Muted,fontSize=9.sp,lineHeight=13.sp);LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){items(sensorInventory){sensor->val canSelect=lenses.any{it.id==sensor.id&&it.cameraXAvailable};Column(Modifier.width(190.dp).clip(RoundedCornerShape(12.dp)).background(Card).padding(10.dp)){Text("${sensor.kind} • ${sensor.facing}",color=Color.White,fontSize=10.sp,fontWeight=FontWeight.Bold);Text("ID ${sensor.id}",color=Muted,fontSize=9.sp);Text("Focal: ${sensor.focal} • ${sensor.pixels} px",color=Muted,fontSize=9.sp);Text(when{canSelect->"Selectable in preview";sensor.standalone->"Standalone ID, not exposed to CameraX";sensor.parentCameraId!=null->"Inside logical camera ${sensor.parentCameraId}";else->"Not independently selectable"},color=if(canSelect)Mint else Color(0xFFFFC46B),fontSize=9.sp);if(sensor.capabilities.startsWith("Metadata unavailable"))Text(sensor.capabilities,color=Muted,fontSize=8.sp)}}};Spacer(Modifier.height(10.dp));Text("VIDEO QUALITY",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold);Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){listOf("SD" to Quality.SD,"HD" to Quality.HD,"FHD" to Quality.FHD,"UHD" to Quality.UHD).forEach{(label,q)->FilterChip(selected=selectedQuality==q,onClick={if(!recOn){selectedQuality=q;status="Video quality set to $label (device fallback may apply)"}else status="Stop recording before changing quality"},enabled=!recOn,label={Text(label,fontSize=10.sp)})}};Text("FRAME RATE",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=8.dp));if(videoCapabilities.fpsRanges.isEmpty()){Text("FPS ranges are not reported for this camera. Recording uses the camera default.",color=Muted,fontSize=9.sp)}else{LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){item{FilterChip(selected=selectedFpsRange==null,onClick={selectedFpsRange=null},enabled=!recOn,label={Text("Auto",fontSize=9.sp)})};items(videoCapabilities.fpsRanges){range->FilterChip(selected=selectedFpsRange==range,onClick={selectedFpsRange=range;status="Requested FPS range ${range.lower}–${range.upper}"},enabled=!recOn,label={Text(if(range.lower==range.upper)"${range.upper} FPS" else "${range.lower}–${range.upper} FPS",fontSize=9.sp)})}}};Text("STABILIZATION",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=8.dp));Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Electronic (EIS)",color=Color.White,fontSize=10.sp);Text(if(videoCapabilities.electronicStabilization)"Supported by selected camera" else "Not reported",color=Muted,fontSize=8.sp)};Switch(checked=videoEisEnabled,onCheckedChange={videoEisEnabled=it;status=if(it)"Electronic stabilization requested" else "Electronic stabilization disabled"},enabled=videoCapabilities.electronicStabilization&&!recOn)};Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Optical (OIS)",color=Color.White,fontSize=10.sp);Text(if(videoCapabilities.opticalStabilization)"Supported by selected camera" else "Not reported",color=Muted,fontSize=8.sp)};Switch(checked=videoOisEnabled,onCheckedChange={videoOisEnabled=it;status=if(it)"Optical stabilization requested" else "Optical stabilization disabled"},enabled=videoCapabilities.opticalStabilization&&!recOn)};if(manualEnabled&&selectedFpsRange!=null)Text("FPS range is not applied while manual exposure is active.",color=Color(0xFFFFC46B),fontSize=9.sp);;if(recOn){Text(if(recPaused)"PAUSED" else "REC",color=if(recPaused)Color.Yellow else Color.Red,fontWeight=FontWeight.Bold,fontSize=12.sp)};Spacer(Modifier.height(10.dp));Row(verticalAlignment=Alignment.CenterVertically){Text("Zoom ${"%.1f".format(zoom)}x",color=Color.White,modifier=Modifier.weight(1f));listOf(1f,2f,3f).forEach{z->Text("${z}x",color=Mint,modifier=Modifier.clickable{zoom=z}.padding(8.dp))}}
 Slider(value=zoom,onValueChange={zoom=it},valueRange=1f..8f)
 Row(verticalAlignment=Alignment.CenterVertically){Text("Exposure",color=Color.White,modifier=Modifier.weight(1f));Text("${ev} EV",color=Mint)};Slider(value=ev.toFloat(),onValueChange={ev=it.toInt()},valueRange=-3f..3f,steps=5)
 Row(verticalAlignment=Alignment.CenterVertically){Text("Flash",color=Muted);listOf("Off" to 0,"Auto" to 1,"On" to 2).forEach{(n,v)->FilterChip(selected=flash==v,onClick={flash=v},label={Text(n)})}}
  Spacer(Modifier.height(10.dp));Text("PHOTO SETTINGS",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp)
 Row(verticalAlignment=Alignment.CenterVertically){Text("Resolution",color=Muted,modifier=Modifier.weight(1f));listOf("4 MP","8 MP","12 MP").forEach{v->FilterChip(selected=photoResolution==v,onClick={if(!recOn&&!captureInProgress){photoResolution=v;status="Photo resolution set to $v. Device may fall back."}},enabled=!recOn&&!captureInProgress,label={Text(v,fontSize=9.sp)})}}
 Row(verticalAlignment=Alignment.CenterVertically){Text("Aspect ratio",color=Muted,modifier=Modifier.weight(1f));listOf("4:3","16:9","1:1").forEach{v->FilterChip(selected=photoAspect==v,onClick={if(!recOn&&!captureInProgress){photoAspect=v;status="Photo aspect ratio set to $v"}},enabled=!recOn&&!captureInProgress,label={Text(v,fontSize=9.sp)})}}
 Row(verticalAlignment=Alignment.CenterVertically){Text("Timer",color=Muted,modifier=Modifier.weight(1f));listOf(0,3,5,10).forEach{v->FilterChip(selected=photoTimer==v,onClick={photoTimer=v},enabled=!captureInProgress,label={Text(if(v==0)"Off" else "${v}s",fontSize=9.sp)})}}
 if(timerCountdown>0)Text("Capturing in $timerCountdown…",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp)
 Row(Modifier.fillMaxWidth().padding(top=6.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("RAW / DNG",color=Mint,fontWeight=FontWeight.Bold,fontSize=11.sp);Text(if(sensorInventory.firstOrNull{it.id==chosen}?.rawSupported==true)"Camera reports RAW support. DNG is saved separately from JPEG." else "RAW is not reported for this selected camera.",color=Muted,fontSize=9.sp)};OutlinedButton(enabled=mode=="PHOTO"&&sensorInventory.firstOrNull{it.id==chosen}?.rawSupported==true&&!rawCaptureInProgress&&!captureInProgress&&!recOn&&!recordStarting&&chosen!=null,onClick={val rawCameraId=chosen;if(rawCameraId==null){status="Select a camera before RAW capture"}else{scope.launch{rawCaptureInProgress=true;captureInProgress=true;status="Releasing CameraX for RAW capture…";try{provider?.unbindAll();camera=null;photo=null;video=null;delay(500);withTimeout(30_000){RawDngCapture.capture(ctx,rawCameraId)};galleryItems=loadGallery(ctx);status="RAW DNG saved in Pictures/CameraLab"}catch(e:Exception){status="RAW capture unavailable: ${e.message?:"unknown error"}. JPEG capture remains available."}finally{rawCaptureInProgress=false;captureInProgress=false;recoveryToken++}}}}){Text(if(rawCaptureInProgress)"Capturing…" else "Capture DNG",fontSize=10.sp)}}
 Spacer(Modifier.height(12.dp))
 Row(verticalAlignment=Alignment.CenterVertically){Text("PRO CONTROLS",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp,modifier=Modifier.weight(1f));Text(if(manualEnabled)"MANUAL" else "AUTO",color=Muted,fontSize=10.sp);Switch(checked=manualEnabled,onCheckedChange={manualEnabled=it})}
 if(manualEnabled){
  Text("ISO ${iso.toInt()}",color=Color.White,fontSize=11.sp)
  Slider(value=iso,onValueChange={iso=it},valueRange=50f..3200f,steps=62)
  val shutterDenom=(1f/shutterSeconds).toInt().coerceAtLeast(2)
  Text("Shutter 1/$shutterDenom sec",color=Color.White,fontSize=11.sp)
  Slider(value=shutterSeconds,onValueChange={shutterSeconds=it},valueRange=0.000125f..0.5f)
  Text("Focus ${"%.2f".format(focusDiopters)} D",color=Color.White,fontSize=11.sp)
  Slider(value=focusDiopters,onValueChange={focusDiopters=it},valueRange=0f..10f)
 }else{Text("Auto ISO • Auto shutter • Continuous autofocus",color=Muted,fontSize=10.sp)}
 Text("WHITE BALANCE",color=Mint,fontSize=11.sp,fontWeight=FontWeight.Bold)
 Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){listOf("Auto" to CaptureRequest.CONTROL_AWB_MODE_AUTO,"Day" to CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,"Cloud" to CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,"Tungsten" to CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT).forEach{(label,value)->FilterChip(selected=whiteBalance==value,onClick={whiteBalance=value},label={Text(label,fontSize=9.sp)})}}
 Spacer(Modifier.height(8.dp));Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center){Button(enabled=!(mode=="PHOTO"&&captureInProgress),onClick={if(mode=="PHOTO"){if(photoTimer==0)takePhoto()else scope.launch{if(captureInProgress)return@launch;captureInProgress=true;for(t in photoTimer downTo 1){timerCountdown=t;delay(1000)};timerCountdown=0;captureInProgress=false;takePhoto()}}else record()},shape=CircleShape,modifier=Modifier.size(82.dp),colors=ButtonDefaults.buttonColors(containerColor=if(recOn)Color(0xFFB3261E)else Mint),contentPadding=PaddingValues(0.dp)){Text(if(mode=="VIDEO"&&recOn)"■" else if(mode=="VIDEO")"●" else "●",fontSize=30.sp,color=Color.White)}}
 Text(if(mode=="PHOTO")"Tap to capture photo" else if(recordStarting)"Starting recording…" else if(recOn)"Tap to stop recording" else "Tap to start video recording",color=Muted,modifier=Modifier.align(Alignment.CenterHorizontally),fontSize=11.sp);if(mode=="VIDEO"&&recOn){Text(String.format(Locale.US,"%02d:%02d",recordedMillis/60000,(recordedMillis/1000)%60),color=Color.White,fontSize=13.sp,fontWeight=FontWeight.Bold,modifier=Modifier.align(Alignment.CenterHorizontally));Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center){OutlinedButton(onClick={if(recPaused)recording?.resume()else recording?.pause()}){Text(if(recPaused)"Resume" else "Pause")};Spacer(Modifier.width(10.dp));OutlinedButton(onClick={recording?.stop()}){Text("Stop")}}}
 Spacer(Modifier.height(10.dp));Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Card).padding(10.dp)){Text("PREVIEW HEALTH",color=Mint,fontWeight=FontWeight.Bold,fontSize=11.sp);Text(previewHealth,color=if(previewHealth=="No preview frames received"||previewHealth=="Preview frames appear very dark")Color(0xFFFFC46B) else Color.White,fontSize=11.sp);Text("Frame analysis checks incoming luminance only. A dark scene can look similar to a camera fault.",color=Muted,fontSize=9.sp)};Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(status,color=Mint,fontSize=11.sp,modifier=Modifier.weight(1f));TextButton(enabled=!recOn&&!recordStarting,onClick={recoveryToken++;status="Releasing camera and retrying…";focusPoint=null}){Text("Recover camera")}};Text("Camera inventory",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp);lenses.forEach{Text("${it.name} • ID ${it.id} • ${it.focal}",color=Color.White,fontSize=11.sp,modifier=Modifier.padding(3.dp))}
 Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("CAMERALAB GALLERY",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp,modifier=Modifier.weight(1f));TextButton(onClick={galleryItems=loadGallery(ctx)}){Text("Refresh")}};if(galleryItems.isEmpty()){Text("No saved CameraLab media found. Capture a photo or video to see it here.",color=Muted,fontSize=10.sp)}else{Text("${galleryItems.size} saved items",color=Muted,fontSize=10.sp);galleryItems.forEach{item->Row(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(RoundedCornerShape(10.dp)).background(Card).padding(10.dp),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("${item.kind} • ${item.name}",color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold);Text("${item.size/1024} KB • ${SimpleDateFormat("dd MMM yyyy HH:mm",Locale.US).format(Date(item.date*1000))}",color=Muted,fontSize=9.sp)};TextButton(onClick={try{val intent=Intent(Intent.ACTION_VIEW).setDataAndType(item.uri,if(item.kind=="PHOTO")"image/*" else "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);ctx.startActivity(intent)}catch(e:Exception){status="No compatible app to open this media"}}){Text("Open")}}}};Text("Gallery shows media saved by CameraLab in its own Pictures and Movies folders. Other gallery files are not scanned.",color=Muted,fontSize=9.sp,modifier=Modifier.padding(bottom=8.dp));Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("CAMERA DIAGNOSTICS",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp,modifier=Modifier.weight(1f));TextButton(onClick={diagnosticText=diagnoseCamera(ctx,chosen)}){Text("Run test")}};if(diagnosticText.isNotEmpty()){Text(diagnosticText,color=Color.White,fontSize=10.sp,lineHeight=15.sp,modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Card).padding(10.dp))};Text("ALL CAMERA SENSORS (CAMERA2)",color=Mint,fontWeight=FontWeight.Bold,fontSize=12.sp,modifier=Modifier.padding(top=10.dp))
 Text("${sensorInventory.size} camera entries reported by Android, including queryable physical sensors.",color=Muted,fontSize=10.sp)
 sensorInventory.forEach{sensor->
  Column(Modifier.fillMaxWidth().padding(vertical=5.dp).clip(RoundedCornerShape(10.dp)).background(Card).padding(10.dp)){
   Row(verticalAlignment=Alignment.CenterVertically){Text("${sensor.kind} • ${sensor.facing}",color=Color.White,fontWeight=FontWeight.Bold,fontSize=11.sp,modifier=Modifier.weight(1f));Text(if(sensor.standalone){if(lenses.any{it.id==sensor.id&&it.cameraXAvailable})"CameraX selectable" else "Standalone ID"}else "Logical-camera only",color=Mint,fontSize=9.sp)}
   Text("ID ${sensor.id} • Focal: ${sensor.focal} • Array: ${sensor.pixels}",color=Muted,fontSize=10.sp)
   Text("Hardware: ${sensor.hardware} • Flash: ${sensor.flash} • AF: ${sensor.autofocus}",color=Muted,fontSize=10.sp)
   Text("Capabilities: ${sensor.capabilities}",color=Muted,fontSize=10.sp)
   Text(if(sensor.rawSupported)"RAW sensor output: Supported (DNG capture available on Android 10+)" else "RAW sensor output: Not reported for this camera",color=if(sensor.rawSupported)Mint else Muted,fontSize=10.sp)
  }
 }
 if(!allowed)Button(onClick=ask){Text("Grant permissions")}
 Text("Photo resolution presets use CameraX fallback when the selected size is unavailable. Aspect ratio crops the saved image. Timer supports 3, 5 and 10 seconds. Tap the preview to focus and meter exposure. Use the ↻ button to switch front/rear cameras. Lens labels are estimates from Android metadata. Macro or ultra-wide may be hidden inside a logical camera and not separately selectable. Manual controls depend on Camera2 hardware and firmware support. Recover camera releases and rebinds the active CameraX use cases, with one automatic retry after a failed open. It cannot repair an Android camera-driver or firmware fault. RAW capability is read from Camera2 metadata. Capture DNG only when the selected camera reports RAW support; CameraLab releases CameraX before opening the direct Camera2 session and rebinds the preview after capture. A vendor camera driver may still reject RAW capture.",color=Muted,fontSize=10.sp,lineHeight=15.sp)
 }}
private fun rearName(f:List<Float>):String{if(f.isEmpty())return "Rear camera";val lo=f.minOrNull()?:return "Rear camera";val hi=f.maxOrNull()?:lo;return when{hi/lo>=1.7f&&lo<=3f->"Rear multi-focal";lo<=2f->"Ultra-wide (possible)";hi>=6f->"Telephoto (possible)";else->"Rear main"}}
