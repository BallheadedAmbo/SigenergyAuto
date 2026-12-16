package com.example.sigenergyauto.car

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import com.example.sigenergyauto.data.EndpointPrefs
import com.example.sigenergyauto.data.SigenCloudRepository

class SigenergyCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    }

    override fun onCreateSession(): Session {
        return object : Session() {
            override fun onCreateScreen(intent: Intent): Screen {
                val repo = SigenCloudRepository(EndpointPrefs(carContext))
                return SigenergyScreen(carContext, repo)
            }
        }
    }
}
