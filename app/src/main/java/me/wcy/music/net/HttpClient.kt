package me.wcy.music.net

import android.util.Log
import com.ihsanbal.logging.Level
import com.ihsanbal.logging.LoggingInterceptor
import top.wangchenyan.common.CommonApp
import top.wangchenyan.common.utils.ServerTime
import me.wcy.music.consts.FilePath
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Created by wangchenyan.top on 2022/6/22.
 */
object HttpClient {

    val okHttpClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .cache(Cache(File(FilePath.httpCache), 32L * 1024L * 1024L))
            .addInterceptor(HeaderInterceptor())
            .addInterceptor(NeteaseDirectInterceptor())
            .addInterceptor(ServerTime)
        if (CommonApp.test) {
            builder.addInterceptor(
                LoggingInterceptor.Builder()
                    .tag("MusicHttp")
                    .setLevel(Level.BASIC)
                    .log(Log.WARN)
                    .build()
            )
        }
        builder.build()
    }
}
