package io.moviedb.standalone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log

/** One persisted wake-up for the process. The work itself lives in local.db. */
class RecoveryJob : JobService() {
    companion object {
        private const val ID = 5055
        private val main = Handler(Looper.getMainLooper())
        private var generation = 0
        private var executing = false

        fun schedule(context: Context) {
            main.post {
                generation++
                val scheduler = context.getSystemService(JobScheduler::class.java)
                if (!executing && scheduler.getPendingJob(ID) == null) {
                    val job = JobInfo.Builder(ID, ComponentName(context, RecoveryJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .setMinimumLatency(10000)
                        .build()
                    if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS)
                        Log.w("MovieDB", "后台调度不可用，将在下次启动时恢复")
                }
            }
        }
    }

    private var current: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        current = params
        executing = true
        Log.i("MovieDB", "后台任务开始检查")
        checkWork(params)
        return true
    }

    private fun checkWork(params: JobParameters) {
        if (current !== params) return
        val revision = generation
        Backend.recover(applicationContext) { pending ->
            main.post {
                if (current !== params) return@post
                if (pending == true || revision != generation) {
                    main.postDelayed({ checkWork(params) }, 2500)
                } else {
                    current = null
                    executing = false
                    jobFinished(params, pending == null)
                    Log.i("MovieDB", if (pending == null) "后台任务等待重试" else "后台任务已完成")
                }
            }
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        current = null
        executing = false
        return true
    }
}
