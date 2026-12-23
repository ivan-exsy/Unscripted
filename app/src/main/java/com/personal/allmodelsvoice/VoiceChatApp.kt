package com.personal.allmodelsvoice

import android.app.Application
import com.personal.allmodelsvoice.data.AppDatabase
import com.personal.allmodelsvoice.data.ChatRepository
import com.personal.allmodelsvoice.data.CrashReporter
import com.personal.allmodelsvoice.data.GlobalSettingsStore
import com.personal.allmodelsvoice.network.AllModelsClient
import com.personal.allmodelsvoice.voice.VoiceSessionController

class VoiceChatApp : Application() {
    lateinit var settingsStore: GlobalSettingsStore
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var chatRepository: ChatRepository
        private set
    lateinit var apiClient: AllModelsClient
        private set
    lateinit var voiceController: VoiceSessionController
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        settingsStore = GlobalSettingsStore(this)
        database = AppDatabase.getInstance(this)
        chatRepository = ChatRepository(database.chatDao(), settingsStore)
        apiClient = AllModelsClient()
        voiceController = VoiceSessionController(
            context = this,
            repository = chatRepository,
            settingsStore = settingsStore,
            apiClient = apiClient
        )
    }
}
