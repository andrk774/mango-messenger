package com.mango.backend.common

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Serializable data class CodeErrorEvent(val type:String,val component:String,val frames:List<String>)
@Serializable data class CodeErrorEnvelope(val source:String,val event:CodeErrorEvent)

/** Delivery keys remain on the server. Never serialize messages or request data. */
object ErrorReporter {
    private val typePattern=Regex("[A-Za-z0-9_.$]{1,120}")
    private val framePattern=Regex("(?:com\\.mango\\.[A-Za-z0-9_.$<>/-]{1,200}:[0-9]{1,8}|/web/[A-Za-z0-9_./-]{1,120}\\.js:[0-9]{1,8}:[0-9]{1,8})")
    private data class Config(val endpoint:URI,val key:String)
    private val config:Config? by lazy {
        runCatching {
            val uri=URI(System.getenv("MANGO_ERROR_TRACKER_URL")?:return@runCatching null)
            val production=uri.scheme=="https"&&uri.authority=="social.mangoecosystem.ru"
            val local=System.getenv("MANGO_ENV")=="TEST"&&uri.scheme=="http"&&uri.host in setOf("127.0.0.1","localhost","[::1]")
            require((production||local)&&uri.userInfo==null&&uri.query==null&&uri.fragment==null&&uri.path=="/api/v1/error-ingest")
            val path=Path.of(System.getenv("MANGO_ERROR_TRACKER_KEY_FILE")?:return@runCatching null)
            require(Files.size(path)<=128);val key=Files.readString(path).trim();require(Regex("[0-9a-f]{64}").matches(key))
            Config(uri,"messenger.$key")
        }.getOrNull()
    }
    private val executor by lazy {ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,ArrayBlockingQueue(32),{r->Thread(r,"error-reports").apply{isDaemon=true}},ThreadPoolExecutor.DiscardPolicy())}
    private var window=System.nanoTime();private var budget=30
    @Synchronized private fun allowance():Boolean {val now=System.nanoTime();if(now-window>=TimeUnit.MINUTES.toNanos(1)){window=now;budget=30};if(budget<=0)return false;budget--;return true}
    fun configured()=config!=null
    fun validClient(e:CodeErrorEnvelope):Boolean=e.source in setOf("web","android")&&e.event.component in setOf("web","android")&&typePattern.matches(e.event.type)&&e.event.frames.size<=12&&e.event.frames.all{framePattern.matches(it)}
    fun send(source:String,event:CodeErrorEvent){
        val cfg=config?:return
        if(!allowance())return
        executor.execute {
            runCatching {
                val body=Json.encodeToString(CodeErrorEnvelope.serializer(),CodeErrorEnvelope(source,event)).toByteArray()
                if(body.size>8192)return@runCatching
                val connection=cfg.endpoint.toURL().openConnection() as HttpURLConnection
                try {connection.instanceFollowRedirects=false;connection.connectTimeout=2000;connection.readTimeout=2000;connection.requestMethod="POST";connection.doOutput=true
                    connection.setRequestProperty("Authorization","Bearer ${cfg.key}");connection.setRequestProperty("Content-Type","application/json");connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use{it.write(body)};connection.responseCode
                }finally{connection.disconnect()}
            }
        }
    }
    fun androidDiagnostic(body:String):CodeErrorEvent? {
        if(!body.startsWith("Mango Messenger Android "))return null
        var type:String?=null;val frames=mutableListOf<String>()
        for(raw in body.lineSequence()){
            val line=raw.trim()
            if(line.startsWith("Тип: ")){if(type!=null)break;type=line.removePrefix("Тип: ");if(!typePattern.matches(type))return null}
            else if(framePattern.matches(line)&&frames.size<12)frames+=line
        }
        return type?.let{CodeErrorEvent(it,"android",frames)}
    }
    fun fromThrowable(error:Throwable):CodeErrorEvent=CodeErrorEvent(
        error.javaClass.name.take(120),"background",error.stackTrace.asSequence().filter{it.className.startsWith("com.mango.")}.map{"${it.className}.${it.methodName}:${it.lineNumber.coerceAtLeast(0)}"}.filter{framePattern.matches(it)}.take(12).toList())
    fun installLogging(){
        if(config==null)return
        val context=LoggerFactory.getILoggerFactory() as? LoggerContext?:return
        val root=context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
        if(root.getAppender("MANGO_ERRORS")!=null)return
        val appender=object:AppenderBase<ILoggingEvent>(){
            override fun append(event:ILoggingEvent){
                if(!event.level.isGreaterOrEqual(Level.ERROR))return
                val error=event.throwableProxy
                val frames=error?.stackTraceElementProxyArray.orEmpty().map{it.stackTraceElement}.filter{it.className.startsWith("com.mango.")}.map{"${it.className}.${it.methodName}:${it.lineNumber.coerceAtLeast(0)}"}.filter{framePattern.matches(it)}.take(12)
                val server=frames.any{it.startsWith("com.mango.backend.app.")}
                val kind=error?.className?.takeIf{typePattern.matches(it)}?:"LogError"
                send(if(server)"server" else "worker",CodeErrorEvent(kind,if(server)"api" else "background",frames))
            }
        }
        appender.context=context;appender.name="MANGO_ERRORS";appender.start();root.addAppender(appender)
    }
}
