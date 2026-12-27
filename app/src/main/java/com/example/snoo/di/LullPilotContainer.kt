package com.example.snoo.di

import android.content.Context
import com.example.snoo.data.SnooRepository
import com.example.snoo.remote.HttpSnooCloudApi
import com.example.snoo.remote.HttpSnooRealtimeClient
import com.example.snoo.storage.SecureCredentialStore

/**
 * Simple manual dependency container for LullPilot.
 */
class LullPilotContainer(context: Context) {
    private val credentialStore by lazy { SecureCredentialStore(context.applicationContext) }
    private val cloudApi by lazy { HttpSnooCloudApi() }
    private val realtimeClient by lazy { HttpSnooRealtimeClient() }

    val repository: SnooRepository by lazy {
        SnooRepository(
            credentialStore = credentialStore,
            cloudApi = cloudApi,
            realtimeClient = realtimeClient,
        )
    }
}
