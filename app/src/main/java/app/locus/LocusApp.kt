package app.locus

import android.app.Application
import app.locus.agent.AgentRunner
import app.locus.data.LocusDb
import app.locus.engine.LlamaEngine
import app.locus.engine.ModelStore
import app.locus.engine.SettingsRepo
import app.locus.storage.SafFs
import app.locus.storage.TextExtractor

/** Manual dependency container; the app is small enough that a DI framework would only add weight. */
class LocusApp : Application() {
    lateinit var db: LocusDb; private set
    lateinit var settings: SettingsRepo; private set
    lateinit var fs: SafFs; private set
    lateinit var extractor: TextExtractor; private set
    lateinit var models: ModelStore; private set
    lateinit var engine: LlamaEngine; private set
    lateinit var runner: AgentRunner; private set

    override fun onCreate() {
        super.onCreate()
        db = LocusDb.create(this)
        settings = SettingsRepo(this)
        fs = SafFs(this)
        extractor = TextExtractor(this)
        models = ModelStore(this)
        engine = LlamaEngine(this, settings)
        runner = AgentRunner(this, db, fs, extractor, engine, settings)
    }
}
