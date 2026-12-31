package com.sana.camera

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs only in the test APK, against a local fixture provided by the tester. */
class StudioSmoke:Instrumentation() {
    override fun onCreate(arguments:Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val notes=StringBuilder()
        fun report(s:String) { notes.appendLine(s); Log.i("SanaSmoke",s) }
        val result=runCatching {
            val ctx=targetContext
            val fixture=File(ctx.filesDir,"fixture.png")
            val photo=StudioPhoto.preview(ctx,Uri.fromFile(fixture))
            val person=checkNotNull(StudioPhoto.portrait(photo)) { "No subject mask" }
            val mask=person.resize(photo.width,photo.height)
            report("Detected person at ${person.centerX}, ${person.centerY}")
            check(StudioRender.recommend(photo,true) in 1..3)
            fun draw(kind:Int,x:Float=.2f,confidence:FloatArray?=mask)=
                StudioRender.render(photo,kind,.8f,x,.3f,confidence)
            val auto=draw(1)
            val sun=draw(2)
            val portrait=draw(3)
            check(!photo.sameAs(auto) && !auto.sameAs(sun) && !portrait.sameAs(auto))
            check(!sun.sameAs(draw(2,.82f)))
            check(!portrait.sameAs(draw(3,confidence=null)))
            check(photo.sameAs(StudioRender.render(photo,1,0f,.5f,.5f,null)))
            report("Three distinct looks, adjustable sun, portrait separation and zero-strength parity OK")
            for(format in SocialFormat.values()) {
                val copy=SocialExport.crop(portrait,format,.3f,.6f)
                if(format==SocialFormat.ORIGINAL) check(copy===portrait)
                else {
                    check(copy.width==format.outputWidth && copy.height==format.outputHeight)
                    copy.recycle()
                }
            }
            val saved=StudioPhoto.export(ctx,Uri.fromFile(fixture),person,
                OutputCrop(SocialFormat.STORY,.5f,.5f),Look(3,.75f,.2f,.3f))
            val exported=ctx.contentResolver.openInputStream(saved)!!.use { BitmapFactory.decodeStream(it) }
            check(exported.width==1080 && exported.height==1920)
            report("Five format geometries and JPEG story export OK")
            val face=Bitmap.createBitmap(photo,56,0,342,410)
            val reader=FaceDetection.getClient(FaceDetectorOptions.Builder()
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).build())
            try {
                val f=Tasks.await(reader.process(InputImage.fromBitmap(face,0)),40,TimeUnit.SECONDS).first()
                report("Smile ${f.smilingProbability} · eyes ${f.leftEyeOpenProbability}, ${f.rightEyeOpenProbability}")
                check(f.smilingProbability!=null && f.leftEyeOpenProbability!=null && f.rightEyeOpenProbability!=null)
            } finally { reader.close() }
            val stopped=CountDownLatch(1)
            var shots=0
            var last=""
            lateinit var watcher:MomentWatcher
            runOnMainSync {
                watcher=MomentWatcher(ctx,{ if(it.isNotEmpty()) last=it },{ shots++; stopped.countDown() })
                watcher.start { face.copy(Bitmap.Config.ARGB_8888,false) }
            }
            stopped.await(24,TimeUnit.SECONDS)
            runOnMainSync { watcher.close() }
            report("Moment triggers=$shots, last hint=$last")
            check(shots==1) { "Expected one stable smile capture" }
        }
        result.exceptionOrNull()?.let { Log.e("SanaSmoke","Test failure",it);notes.appendLine(it.toString()) }
        finish(if(result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,Bundle().apply {
            putString("stream",notes.toString())
        })
    }
}

