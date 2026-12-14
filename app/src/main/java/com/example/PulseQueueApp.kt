package com.example

import android.app.Application
import android.content.Context
import com.example.data.ConfigRepository
import com.example.data.DataStoreCookieJar
import com.example.data.db.AppDatabase
import com.example.engine.AutomationEngine
import com.example.network.InstagramHttpClient
import com.example.network.PrSocialHttpClient
import com.example.service.NotificationHelper
import com.google.gson.Gson

class AppContainer(context: Context) {
    private val gson = Gson()
    val cookieJar = DataStoreCookieJar(context, gson)
    val configRepository = ConfigRepository(context, cookieJar)
    val database = AppDatabase.build(context)
    val taskQueueDao = database.taskQueueDao()
    val igClient = InstagramHttpClient(cookieJar, gson)
    val prClient = PrSocialHttpClient(gson)
    val automationEngine = AutomationEngine(
        configRepository = configRepository,
        dao = taskQueueDao,
        igClient = igClient,
        prClient = prClient,
    )
}

class PulseQueueApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        NotificationHelper.ensureChannel(this)
    }
}
