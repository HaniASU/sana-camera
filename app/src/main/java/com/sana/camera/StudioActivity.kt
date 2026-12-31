package com.sana.camera

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.Executors

/** Non-destructive comparison. The camera's saved original is never opened for writing. */
class StudioActivity : ComponentActivity() {
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var source:Uri
    private lateinit var photo:SocialCrop
    private lateinit var hint:TextView
    private lateinit var strength:SeekBar
    private lateinit var amount:TextView
    private lateinit var status:TextView
    private lateinit var busy:LinearLayout
    private lateinit var save:TextView
    private lateinit var share:TextView
    private lateinit var compare:TextView
    private lateinit var batch:TextView
    private val images=arrayOfNulls<Bitmap>(4)
    private val thumbs=ArrayList<ImageView>()
    private val titles=ArrayList<TextView>()
    private val presets=ArrayList<TextView>()
    private val values=intArrayOf(0,75,68,72)
    private var subject:Matte?=null
    private var chosen=1
    private var recommended=1
    private var format=SocialFormat.ORIGINAL
    private var holding=false
    private var loading=true
    private var saving=false
    private var revision=0
    private val max=ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap=ViewGroup.LayoutParams.WRAP_CONTENT
    private val colors=0xff232529.toInt()
    private val sizes=SocialFormat.values()
    private val update=Runnable { renderCurrent() }
    private fun look(i:Int)=Look(i,values[i]/100f,photo.sunX,photo.sunY)
    private fun name(i:Int)=when(i) {
        0 -> "Original"
        1 -> "Enhance"
        2 -> "Sun"
        else -> if(subject==null) "Cinema" else "Portrait"
    }

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        source=intent.data ?: return finish()
        WindowCompat.setDecorFitsSystemWindows(window,false)
        layout()
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true){
            override fun handleOnBackPressed() { leave() }
        })
        process()
    }
    private fun leave() {
        if (!saving) finish() else toast("Saving your copy")
    }
    override fun onDestroy() {
        revision++
        photoOrNull()?.removeCallbacks(update)
        worker.shutdown()
        super.onDestroy()
    }
    private fun photoOrNull()=if(::photo.isInitialized) photo else null
    private fun toast(text:String) = Toast.makeText(this,text,Toast.LENGTH_SHORT).show()
    private fun row()=LinearLayout(this).apply { gravity=Gravity.CENTER }
    private fun label(title:String,sp:Float=14f,color:Int=PAPER) = TextView(this).apply {
        text=title
        textSize=sp
        gravity=Gravity.CENTER
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        isSingleLine=true
        setTextColor(color)
    }
    private fun weight(height:Int,margin:Int=0,share:Float=1f)=
        LinearLayout.LayoutParams(0,dp(height),share).apply { leftMargin=dp(margin);rightMargin=dp(margin) }
    private fun button(name:String,accent:Boolean=false,click:()->Unit) =
        label(name,14f,if(accent) INK else PAPER).apply {
            background=pill(if(accent) ACCENT else colors,14)
            setOnClickListener { click() }
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun layout() {
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(INK)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v,insets ->
            val b=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left,b.top,b.right,b.bottom)
            insets
        }
        val head=row()
        head.addView(label("×",28f).apply {
            contentDescription="Back to camera"
            setOnClickListener { leave() }
        },dp(48),max)
        head.addView(label("✦  Magic Shot",18f,ACCENT).apply {
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            typeface=Typeface.DEFAULT_BOLD
        },weight(50))
        compare=label("Hold to compare",12f).apply {
            background=pill(colors,12)
            setOnTouchListener { _,e ->
                if (loading || saving) return@setOnTouchListener false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { holding=true; display() }
                    MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_UP -> { holding=false; display() }
                }
                true
            }
        }
        head.addView(compare,dp(115),dp(35))
        head.setPadding(0,0,dp(14),0)
        root.addView(head,max,dp(54))
        val stage=FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        photo=SocialCrop(this).apply { sunX=.24f; sunY=.22f }
        stage.addView(photo,FrameLayout.LayoutParams(max,max))
        busy=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER
            setBackgroundColor(0x85000000.toInt())
            isClickable=true
        }
        busy.addView(ProgressBar(this),dp(34),dp(34))
        status=label("Preparing your photo",14f)
        busy.addView(status,max,dp(46))
        stage.addView(busy,FrameLayout.LayoutParams(max,max))
        root.addView(stage,LinearLayout.LayoutParams(max,0,1f))
        hint=label("Original preserved",12f,MUTED)
        hint.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        hint.setPadding(dp(8),0,dp(8),0)
        root.addView(hint,max,dp(32))
        val strip=row().apply {setPadding(dp(8),0,dp(8),0)}
        for (i in 0..3) {
            val cell=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER }
            val img=ImageView(this).apply {
                background=pill(colors,11)
                scaleType=ImageView.ScaleType.CENTER_CROP
                clipToOutline=true
            }
            val title=label(name(i),12f,MUTED)
            cell.addView(img,max,dp(54));cell.addView(title,max,dp(25))
            cell.setOnClickListener { if(!loading && !saving) select(i) }
            strip.addView(cell,weight(80,4))
            thumbs.add(img);titles.add(title)
        }
        root.addView(strip,max,dp(82))
        val tuning=row().apply { setPadding(dp(13),0,dp(12),0) }
        tuning.addView(label("Amount",12f,MUTED),dp(56),max)
        strength=SeekBar(this).apply {
            max=100
            contentDescription="Effect strength"
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar:SeekBar,level:Int,user:Boolean) {
                    amount.text="$level%"
                    if(user && !loading && !saving && chosen!=0) {
                        values[chosen]=level
                        requestRender(70)
                    }
                }
                override fun onStartTrackingTouch(bar:SeekBar) {}
                override fun onStopTrackingTouch(bar:SeekBar) { if (!saving) requestRender(0) }
            })
        }
        amount=label("",13f,ACCENT)
        tuning.addView(strength,weight(44))
        tuning.addView(amount,dp(45),max)
        root.addView(tuning,max,dp(45))
        val formats=row().apply {setPadding(dp(6),0,dp(6),0)}
        for (size in sizes) {
            val v=label(if(size==SocialFormat.ORIGINAL) "Full" else size.label(),12f)
            v.setOnClickListener { if(!loading && !saving) chooseFormat(size) }
            presets.add(v)
            formats.addView(v,weight(36,1))
        }
        root.addView(formats,max,dp(43))
        val controls=row().apply {setPadding(dp(9),dp(4),dp(9),dp(7))}
        batch=button("Save 3") { export(all=true) }
        share=button("Share") { export(send=true) }
        save=button("Save copy",true) { export() }
        controls.addView(batch,weight(46,3))
        controls.addView(share,weight(46,3))
        controls.addView(save,weight(46,3,1.27f))
        root.addView(controls,max,dp(65))
        setContentView(root)
        controlsEnabled(false)
    }
    private fun controlsEnabled(ok:Boolean) {
        for(v in listOf(save,share,batch,compare)) {
            v.isEnabled=ok
            v.alpha=if(ok) 1f else .48f
        }
        strength.isEnabled=ok && chosen!=0
        photo.isEnabled=ok
    }
    private fun process() {
        worker.execute {
            runCatching {
                val base=StudioPhoto.preview(applicationContext,source)
                val auto=StudioPhoto.render(base,Look(1,.75f,.24f,.22f),null)
                runOnUiThread {
                    if(!isDestroyed && !isFinishing) {
                        photo.setPhoto(auto,SocialFormat.ORIGINAL)
                        status.text="Preparing light and portrait"
                    }
                }
                val person=StudioPhoto.portrait(base)
                val mask=person?.resize(base.width,base.height)
                val sun=StudioPhoto.render(base,Look(2,.68f,.24f,.22f),mask)
                val cinema=StudioPhoto.render(base,Look(3,.72f,.24f,.22f),mask)
                val pick=StudioRender.recommend(base,person!=null).coerceIn(1,3)
                runOnUiThread {
                    if(isDestroyed || isFinishing) return@runOnUiThread
                    subject=person
                    recommended=pick
                    val list=arrayOf(base,auto,sun,cinema)
                    for(i in list.indices) {
                        images[i]=list[i]
                        thumbs[i].setImageBitmap(list[i])
                    }
                    busy.visibility=View.GONE
                    loading=false
                    controlsEnabled(true)
                    chooseFormat(SocialFormat.ORIGINAL)
                    select(pick)
                    Log.i("SanaStudio","Three looks ready, portrait=${person!=null}, suggested=$pick")
                }
            }.onFailure { e ->
                Log.e("SanaStudio","Could not prepare previews",e)
                runOnUiThread {
                    if(!isDestroyed) {
                        toast("Unable to open this photo")
                        finish()
                    }
                }
            }
        }
    }
    private fun chooseFormat(next:SocialFormat) {
        format=next
        presets.forEachIndexed { index, label ->
            val active=sizes[index]==next
            label.background=if(active) pill(0xff382e1e.toInt(),13) else null
            label.setTextColor(if(active) ACCENT else MUTED)
            label.isSelected=active
        }
        val person=subject
        display(person?.centerX ?: .5f,person?.centerY ?: .5f)
        updateHint()
    }
    private fun select(index:Int) {
        chosen=index
        for (i in titles.indices) {
            titles[i].text=(if(i==recommended) "★ " else "")+name(i)
            titles[i].setTextColor(if(i==index) ACCENT else MUTED)
            thumbs[i].background=pill(colors,11).apply {
                if(i==index) setStroke(dp(2),ACCENT)
            }
            val pad=if(i==index) dp(3) else 0
            thumbs[i].setPadding(pad,pad,pad,pad)
            thumbs[i].isSelected=i==index
        }
        strength.progress=values[index]
        strength.isEnabled=index!=0
        amount.text=if(index==0) "—" else "${values[index]}%"
        display()
        updateHint()
    }
    private fun display(x:Float=photo.centerX,y:Float=photo.centerY) {
        val index=if(holding) 0 else chosen
        val image=images[index] ?: return
        photo.onLight=if (index==2) { _,_ -> requestRender(0) } else null
        photo.setPhoto(image,format,x,y)
    }
    private fun updateHint() {
        val size=if(format==SocialFormat.ORIGINAL) "" else "${format.outputWidth} × ${format.outputHeight}   ·   "
        val copy=when {
            chosen==2 -> "Tap to place the sun"
            format!=SocialFormat.ORIGINAL -> "Drag to reframe"
            chosen==3 && subject==null -> "Color only · No person detected"
            chosen==3 -> "Cinematic Portrait · Soft background"
            chosen==0 -> "Original · No edits"
            else -> "Balanced light and detail"
        }
        hint.text=size+copy
    }
    private fun requestRender(delay:Long) {
        revision++
        photo.removeCallbacks(update)
        // Flush the previous style even if another thumbnail is selected during a drag.
        if(delay==0L) renderCurrent() else photo.postDelayed(update,delay)
    }
    private fun renderCurrent() {
        if(chosen==0 || saving || loading) return
        val base=images[0] ?: return
        val seq=revision
        val spec=look(chosen)
        worker.execute {
            val frame=runCatching { StudioPhoto.render(base,spec,
                if(spec.style>=2) subject?.resize(base.width,base.height) else null) }.getOrNull()
            runOnUiThread {
                if(isDestroyed || isFinishing || seq!=revision) return@runOnUiThread
                if(frame==null) {
                    toast("Preview unavailable")
                    return@runOnUiThread
                }
                images[spec.style]=frame
                thumbs[spec.style].setImageBitmap(frame)
                if(chosen==spec.style) display()
            }
        }
    }
    private fun export(all:Boolean=false,send:Boolean=false) {
        if(saving || loading) return
        val crop=OutputCrop(format,photo.centerX,photo.centerY)
        val items=if(all) (1..3).map { look(it) } else listOf(look(chosen))
        saving=true
        controlsEnabled(false)
        busy.visibility=View.VISIBLE
        status.text=if(all) "Saving three looks" else "Preparing copy"
        worker.execute {
            val files=mutableListOf<Uri>()
            val error=runCatching {
                items.forEach { files.add(StudioPhoto.export(applicationContext,source,subject,crop,it)) }
            }.exceptionOrNull()
            if(error!=null) Log.e("SanaStudio","Export failed after ${files.size} copies",error)
            else Log.i("SanaStudio","Saved ${files.size} · ${crop.format} · styles=${items.map{it.style}}")
            runOnUiThread {
                if(isDestroyed || isFinishing) return@runOnUiThread
                saving=false
                busy.visibility=View.GONE
                controlsEnabled(true)
                when {
                    error!=null -> toast("Saved ${files.size} of ${items.size}. Check free space.")
                    send && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) -> {
                        val intent=Intent(Intent.ACTION_SEND).apply {
                            type="image/jpeg"
                            putExtra(Intent.EXTRA_STREAM,files.single())
                            clipData=ClipData.newUri(contentResolver,"Sana",files.single())
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(intent,"Share photo"))
                    }
                    else -> toast("Saved in Pictures/Sana")
                }
            }
        }
    }
}
