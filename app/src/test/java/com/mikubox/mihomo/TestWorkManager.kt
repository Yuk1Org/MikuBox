package com.mikubox.mihomo

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun initializeWorkManagerForTests(context: Context) {
    preloadRobolectricSqlite()
    if (!WorkManager.isInitialized()) {
        WorkManager.initialize(context, Configuration.Builder().build())
    }
    awaitWorkManagerStartup(context)
}

internal fun preloadRobolectricSqlite() {
    SQLiteDatabase.openOrCreateDatabase(":memory:", null).use { database ->
        database.rawQuery("SELECT 1", null).close()
    }
}

internal fun awaitWorkManagerStartup(context: Context, timeoutSeconds: Long = 15) {
    val workManager = WorkManager.getInstance(context) as WorkManagerImpl
    val finished = CountDownLatch(1)
    workManager.workTaskExecutor.serialTaskExecutor.execute { finished.countDown() }
    check(finished.await(timeoutSeconds, TimeUnit.SECONDS)) {
        "WorkManager startup did not finish on its serial task executor"
    }
}
