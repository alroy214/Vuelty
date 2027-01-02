package com.vuelty.travel

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripLocalIncarnationRoomTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val day=LocalDate.of(2031,6,1)
    private fun trip(id:String,demo:Boolean=false)=TripRow(id,"Fixture "+id,"City",day.toString(),
        day.plusDays(5).toString(),1,"17","EUR","Keep","Balanced",demo,7)
    private val event=EventRow("first","event","Protected",day.toString(),"09:00","10:00","SIGHTSEEING",
        "Place","Keep notes",true)
    private val stay=StayRow("first","stay","Hôtel",day.toString(),day.plusDays(1).toString(),"Address","Reference")
    private val google=TripGoogleForegroundOrigin("first","776f7dfa-3ab1-4c10-b24e-8a7d53096db8")

    private data class Table(val columns:List<String>,val rows:List<List<String?>>)
    private fun oldEvidence(db:SupportSQLiteDatabase):Map<String,Table>{
        val tables=db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table','trip_local_incarnation','trip_checklist_operation') ORDER BY name")
            .use{c->buildList{while(c.moveToNext())add(c.getString(0))}}
        return tables.associateWith{name->db.query("SELECT * FROM `"+name+"` ORDER BY rowid").use{c->
            val columns=c.columnNames.toList()
            Table(columns,buildList{while(c.moveToNext())add(List(c.columnCount){i->if(c.isNull(i))null else c.getString(i)})})
        }}
    }

    /** Construct v9 directly from the actual preexisting base v2 DDL and prior production
     * migrations. No v10 table ever exists in this old database. Room must run v9→v10. */
    private fun createV9(name:String,version:Int=9):Map<String,Table>{
        val helper=FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object:SupportSQLiteOpenHelper.Callback(version){
                override fun onConfigure(db:SupportSQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
                override fun onCreate(db:SupportSQLiteDatabase){
                    db.execSQL("CREATE TABLE trips (id TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,destinations TEXT NOT NULL,start TEXT NOT NULL,end TEXT NOT NULL,travelers INTEGER NOT NULL,budget TEXT NOT NULL,currency TEXT NOT NULL,interests TEXT NOT NULL,pace TEXT NOT NULL,demo INTEGER NOT NULL,revision INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE events (tripId TEXT NOT NULL,id TEXT NOT NULL,title TEXT NOT NULL,date TEXT NOT NULL,start TEXT NOT NULL,end TEXT,category TEXT NOT NULL,location TEXT NOT NULL,notes TEXT NOT NULL,locked INTEGER NOT NULL,travelTiming TEXT,PRIMARY KEY(tripId,id),FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                    db.execSQL("CREATE INDEX index_events_tripId ON events(tripId)")
                    db.execSQL("CREATE TABLE stays (tripId TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,checkIn TEXT NOT NULL,checkOut TEXT NOT NULL,address TEXT NOT NULL,reference TEXT NOT NULL,PRIMARY KEY(tripId,id),FOREIGN KEY(tripId) REFERENCES trips(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                    db.execSQL("CREATE INDEX index_stays_tripId ON stays(tripId)")
                    db.execSQL("CREATE TABLE metadata (`key` TEXT NOT NULL PRIMARY KEY,value TEXT NOT NULL)")
                    listOf(TravelDatabase.MIGRATION_2_3,TravelDatabase.MIGRATION_3_4,
                        TravelDatabase.MIGRATION_4_5,TravelDatabase.MIGRATION_5_6,TravelDatabase.MIGRATION_6_7,
                        TravelDatabase.MIGRATION_7_8,TravelDatabase.MIGRATION_8_9).forEach{it.migrate(db)}
                }
                override fun onUpgrade(db:SupportSQLiteDatabase,oldVersion:Int,newVersion:Int){
                    error("v9 fixture only")
                }
            }).build())
        return try{
            val old=helper.writableDatabase
            for(t in listOf(trip("first"),trip("second"),trip("demo",true))){
                old.execSQL("INSERT INTO trips VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",arrayOf(t.id,t.title,t.destinations,
                    t.start,t.end,t.travelers,t.budget,t.currency,t.interests,t.pace,if(t.demo)1 else 0,t.revision))
            }
            old.execSQL("INSERT INTO events VALUES (?,?,?,?,?,?,?,?,?,?,?)",arrayOf(event.tripId,event.id,event.title,
                event.date,event.start,event.end,event.category,event.location,event.notes,1,event.travelTiming))
            old.execSQL("INSERT INTO stays VALUES (?,?,?,?,?,?,?)",arrayOf(stay.tripId,stay.id,stay.name,stay.checkIn,
                stay.checkOut,stay.address,stay.reference))
            old.execSQL("INSERT INTO metadata VALUES ('fixture-meta','preserved')")
            old.execSQL("INSERT INTO trip_google_foreground_origin VALUES (?,?)",arrayOf(google.tripId,google.generation))
            old.execSQL("INSERT INTO trip_calendar_native_origin VALUES (?,?,?)",arrayOf(event.tripId,event.id,
                "312d908a-3739-4d78-be18-cb4ce05810df"))
            old.query("SELECT COUNT(*) FROM sqlite_master WHERE name='trip_local_incarnation'").use{c->
                assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0))
            }
            if(version==10)TravelDatabase.MIGRATION_9_10.migrate(old)
            assertEquals(version,old.version)
            old.query("SELECT COUNT(*) FROM sqlite_master WHERE name='trip_checklist_operation'").use{c->
                assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0))
            }
            oldEvidence(old)
        }finally{helper.close()}
    }
    private fun open(name:String)=Room.databaseBuilder(context,TravelDatabase::class.java,name)
        .addMigrations(TravelDatabase.MIGRATION_9_10,TravelDatabase.MIGRATION_10_11,TravelDatabase.MIGRATION_11_12).build()
    private inline fun <R> TravelDatabase.withFixture(block:(TravelDatabase)->R):R =
        try { block(this) } finally { close() }

    @Test fun v9MigrationPopulatesAllTripsPreservesEveryPriorTableAndReopensStable(){
        val name="neutral-v9-"+UUID.randomUUID()
        try{
            val evidence=createV9(name)
            lateinit var markers:Map<String,TripLocalIncarnation>
            val ids=listOf("first","second","demo")
            open(name).withFixture{db->
                val dao=db.travelDao()
                assertEquals(11,db.openHelper.readableDatabase.version)
                assertEquals(evidence,oldEvidence(db.openHelper.readableDatabase))
                markers=ids.associateWith{checkNotNull(dao.localTripIncarnation(it))}
                assertTrue(markers.values.all{it.generation>0})
                assertEquals(3,markers.values.map{it.generation}.distinct().size)
                assertEquals(trip("first"),dao.trip("first"));assertEquals(listOf(event),dao.events("first"))
                assertEquals(listOf(stay),dao.stays("first"));assertEquals("preserved",dao.meta("fixture-meta"))
                assertEquals(google,dao.googleForegroundOrigin("first"))
                assertNull(dao.googleForegroundOrigin("second"));assertNull(dao.googleForegroundOrigin("demo"))
            }
            open(name).withFixture{db->
                val dao=db.travelDao();val repo=TripRepository(dao)
                assertEquals(markers,ids.associateWith{checkNotNull(dao.localTripIncarnation(it))})
                assertEquals(evidence,oldEvidence(db.openHelper.readableDatabase))
                val old=checkNotNull(dao.trip("second"))
                val edited=Trip(old.id,"Edited",old.destinations,day,day.plusDays(5),1,"17","EUR","Keep","Balanced")
                assertTrue(repo.edit(edited))
                assertEquals(markers.getValue("second"),dao.localTripIncarnation("second"))
                assertEquals(google,dao.googleForegroundOrigin("first"))
            }
        }finally{context.deleteDatabase(name)}
    }

    @Test fun actualV10ToV11MigrationPreservesAllPriorRowsAndNeutralIdentity(){
        val name="checklist-v10-"+UUID.randomUUID()
        try{
            val before=createV9(name,10)
            val helper=FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name).callback(object:SupportSQLiteOpenHelper.Callback(10){
                    override fun onCreate(db:SupportSQLiteDatabase)=error("missing v10")
                    override fun onUpgrade(db:SupportSQLiteDatabase,oldVersion:Int,newVersion:Int)=error("unexpected upgrade")
                }).build())
            val exactNeutral=try{helper.readableDatabase.query("SELECT generation,tripId FROM trip_local_incarnation ORDER BY generation").use{c->
                buildList{while(c.moveToNext())add(TripLocalIncarnation(c.getLong(0),c.getString(1)))}
            }}finally{helper.close()}
            open(name).withFixture{db->
                val dao=db.travelDao()
                assertEquals(11,db.openHelper.readableDatabase.version)
                assertEquals(before,oldEvidence(db.openHelper.readableDatabase))
                assertEquals(exactNeutral,exactNeutral.map{dao.localTripIncarnation(it.tripId)})
                assertTrue(exactNeutral.all{dao.checklistOperationCount(it.tripId)==0})
            }
            open(name).withFixture{db->
                assertEquals(before,oldEvidence(db.openHelper.readableDatabase))
                assertTrue(exactNeutral.all{db.travelDao().localTripIncarnation(it.tripId)==it})
            }
        }finally{context.deleteDatabase(name)}
    }

    @Test fun freshCreationFailureRollsBackAndHighestDeletedGenerationIsNeverReusedAfterReopen(){
        val name="neutral-fresh-"+UUID.randomUUID()
        try{
            lateinit var old:TripLocalIncarnation
            open(name).withFixture{db->
                val dao=db.travelDao()
                val raw=trip("first")
                dao.create(raw,listOf(event),listOf(stay))
                val first=checkNotNull(dao.localTripIncarnation("first"))
                assertTrue(first.generation>0);assertNull(dao.googleForegroundOrigin("first"))
                db.openHelper.writableDatabase.execSQL("CREATE TRIGGER ignore_neutral_fixture BEFORE INSERT ON trip_local_incarnation WHEN NEW.tripId='ignored' BEGIN SELECT RAISE(IGNORE); END")
                assertTrue(runCatching{dao.create(trip("ignored"),emptyList(),emptyList())}.isFailure)
                assertNull(dao.trip("ignored"));assertNull(dao.localTripIncarnation("ignored"))
                db.openHelper.writableDatabase.execSQL("DROP TRIGGER ignore_neutral_fixture")
                dao.create(trip("second"),emptyList(),emptyList())
                old=checkNotNull(dao.localTripIncarnation("second"))
                assertTrue(old.generation>first.generation)
                assertEquals(1,dao.deleteTrip("second"))
                assertNull(dao.localTripIncarnation("second"));assertNull(dao.trip("second"))
                assertTrue(runCatching{db.openHelper.writableDatabase.execSQL(
                    "INSERT INTO trip_local_incarnation(tripId) VALUES ('missing')")}.isFailure)
                assertNull(dao.localTripIncarnation("missing"))
            }
            open(name).withFixture{db->
                val dao=db.travelDao()
                dao.create(trip("second"),emptyList(),emptyList())
                val fresh=checkNotNull(dao.localTripIncarnation("second"))
                assertTrue(fresh.generation>old.generation);assertNotEquals(old,fresh)
                assertEquals(trip("second"),dao.trip("second"));assertNull(dao.googleForegroundOrigin("second"))
                assertEquals(listOf(event),dao.events("first"));assertEquals(listOf(stay),dao.stays("first"))
            }
        }finally{context.deleteDatabase(name)}
    }
}
