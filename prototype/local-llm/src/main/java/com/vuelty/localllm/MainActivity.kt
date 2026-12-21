package com.vuelty.localllm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Switch
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var status: TextView
    private lateinit var answer: TextView
    private lateinit var prompt: EditText
    private lateinit var load: Button
    private lateinit var remove: Button
    private lateinit var ask: Button
    private lateinit var model: ModelStore
    private lateinit var assistant: LocalTravelAssistant
    private lateinit var modelCache: File
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = ModelStore(File(noBackupFilesDir, "models"))
        modelCache = File(cacheDir, "local-model")
        assistant = LocalTravelAssistant(model, modelCache)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        fun add(view: View) { body.addView(view) }
        add(TextView(this).apply { setText(R.string.explanation) })
        status = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        add(status)
        load = Button(this).apply {
            setText(R.string.import_model)
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, 1)
            }
        }
        add(load)
        remove = Button(this).apply {
            setText(R.string.remove_model)
            setOnClickListener {
                task {
                    withContext(Dispatchers.IO) {
                        check(!model.installed.exists() || model.installed.delete())
                        check(modelCache.deleteRecursively())
                    }
                    answer.text = ""
                }
            }
        }
        add(remove)
        prompt = EditText(this).apply {
            setHint(R.string.prompt_hint)
            filters = arrayOf(InputFilter.LengthFilter(600))
            isSaveEnabled = false
        }
        add(prompt)
        val search = Switch(this).apply {
            setText(R.string.online_search)
            isChecked = false
            isSaveEnabled = false
        }
        val destination = EditText(this).apply {
            setHint(R.string.destination_hint)
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(80))
            isSaveEnabled = false
            visibility = View.GONE
        }
        add(search)
        add(destination)
        search.setOnCheckedChangeListener { _, enabled ->
            destination.visibility = if (enabled) View.VISIBLE else View.GONE
        }
        val sources = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ask = Button(this).apply {
            setText(R.string.ask)
            setOnClickListener {
                val question = prompt.text.toString().trim()
                if (question.isBlank()) return@setOnClickListener
                answer.text = ""
                sources.removeAllViews()
                val online = search.isChecked
                val publicDestination = destination.text.toString().trim()
                task {
                    val searchRequested = approvedOnlineDestination(online, publicDestination) != null &&
                        assistant.requestsSearch(question)
                    if (!searchRequested) {
                        answer.text = assistant.ask(question)
                        return@task
                    }
                    val retrieved = try { WikivoyageSearch().find(publicDestination) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                    val result = assistant.grounded().rank(publicDestination, question, retrieved)
                    if (result.sources.isEmpty()) {
                        answer.text = getString(R.string.search_unavailable) + "\n\n" + assistant.ask(question)
                        return@task
                    }
                    answer.text = result.modelNote?.let { note ->
                        getString(R.string.model_note, note.text, note.citedSources.first().title)
                    } ?: getString(R.string.sources_only)
                    result.sources.forEach { source ->
                        sources.addView(Button(this@MainActivity).apply {
                            text = source.title
                            setOnClickListener {
                                try {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source.canonicalUrl))
                                        .addCategory(Intent.CATEGORY_BROWSABLE))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    answer.setText(R.string.browser_unavailable)
                                }
                            }
                        })
                        sources.addView(TextView(this@MainActivity).apply { text = source.excerpt })
                    }
                }
            }
        }
        add(ask)
        answer = TextView(this).apply { setTextIsSelectable(true); isSaveEnabled = false }
        add(answer)
        add(sources)
        setContentView(ScrollView(this).apply { addView(body) })
        render()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (uri.scheme != "content") return
        task {
            withContext(Dispatchers.IO) {
                val ctx = currentCoroutineContext()
                checkNotNull(contentResolver.openInputStream(uri)).use {
                    model.install(it) { ctx.ensureActive() }
                }
            }
        }
    }

    private fun render(failed: Boolean = false) {
        val available = model.available()
        load.isEnabled = !busy
        remove.isEnabled = !busy && available
        ask.isEnabled = !busy && available
        status.setText(when {
            busy -> R.string.busy
            failed -> R.string.failed
            available -> R.string.ready
            else -> R.string.missing
        })
    }

    private fun task(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        render()
        scope.launch {
            var failed = false
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            catch (_: LinkageError) { failed = true }
            finally { busy = false; if (!isDestroyed) render(failed) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
