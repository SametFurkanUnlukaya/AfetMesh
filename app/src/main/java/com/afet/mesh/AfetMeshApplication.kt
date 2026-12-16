package com.afet.mesh

import android.app.Application

/**
 * Uygulama başlatıldığında [AfetMeshContainer] bağımlılık grafiğini ilklendiren [Application] sınıfı.
 */
class AfetMeshApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AfetMeshContainer.initialize(this)
    }
}
