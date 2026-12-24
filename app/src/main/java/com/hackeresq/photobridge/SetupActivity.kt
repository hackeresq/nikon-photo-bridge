package com.hackeresq.photobridge

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.hackeresq.photobridge.databinding.ActivitySetupBinding

/** Walks through the first setup of the app and the camera, one step at a time. */
class SetupActivity : AppCompatActivity() {
    private enum class Step { WELCOME, CAMERA, WIFI, FTP, FINISH }

    private lateinit var binding: ActivitySetupBinding
    private val wifiFields = WifiFields(this)
    private lateinit var ftpFields: FtpFields
    private var step = Step.WELCOME
    private val useFtp by lazy { Settings.load(this).useFtp }
    private val steps by lazy { if (useFtp) Step.entries else Step.entries - Step.FTP }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.padForSystemBars()

        wifiFields.attach(binding.wifi)
        ftpFields = FtpFields(binding.ftp)
        if (savedInstanceState == null) {
            val saved = Settings.load(this)
            wifiFields.show(saved)
            ftpFields.show(saved)
        } else {
            step = Step.entries[savedInstanceState.getInt(STEP)]
        }

        binding.next.setOnClickListener { goForward() }
        binding.back.setOnClickListener { goBack() }
        onBackPressedDispatcher.addCallback(this) { goBack() }
        showStep()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        wifiFields.updateAvailability()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STEP, step.ordinal)
    }

    override fun onDestroy() {
        wifiFields.close()
        super.onDestroy()
    }

    private fun goForward() {
        val saved = Settings.load(this)
        val entered = when (step) {
            Step.WIFI -> wifiFields.readInto(saved)
            Step.FTP -> ftpFields.readInto(saved)
            else -> saved
        }
        val problem = when (step) {
            Step.WIFI -> entered.wifiProblem()
            Step.FTP -> entered.ftpProblem()
            else -> null
        }
        if (problem != null) {
            binding.problem.text = problem
            binding.problem.visibility = View.VISIBLE
            return
        }
        Settings.save(this, entered)
        if (step == Step.FINISH) leave(finished = true) else moveTo(steps[steps.indexOf(step) + 1])
    }

    private fun goBack() {
        if (step == Step.WELCOME) leave(finished = false) else moveTo(steps[steps.indexOf(step) - 1])
    }

    /** Finished or skipped: either way, do not start it by itself again. */
    private fun leave(finished: Boolean) {
        val saved = Settings.load(this)
        // The main screen takes over with the steps that need the bridge to be running.
        Settings.save(this, saved.copy(setupDone = true, awaitingFirstPhoto = finished || saved.awaitingFirstPhoto))
        finish()
    }

    private fun moveTo(next: Step) {
        step = next
        showStep()
        binding.scroll.scrollTo(0, 0)
    }

    private fun showStep() {
        binding.progress.text = getString(R.string.setup_progress, steps.indexOf(step) + 1, steps.size)
        binding.title.text = resources.getStringArray(R.array.setup_titles)[step.ordinal]
        binding.body.text = resources.getStringArray(if (useFtp) R.array.setup_bodies_ftp else R.array.setup_bodies)[step.ordinal]
        binding.wifi.root.visibility = if (step == Step.WIFI) View.VISIBLE else View.GONE
        binding.ftp.root.visibility = if (step == Step.FTP) View.VISIBLE else View.GONE
        binding.problem.visibility = View.GONE
        binding.back.setText(if (step == Step.WELCOME) R.string.setup_skip else R.string.back)
        binding.next.setText(if (step == Step.FINISH) R.string.setup_done else R.string.setup_next)
    }

    private companion object {
        const val STEP = "step"
    }
}
