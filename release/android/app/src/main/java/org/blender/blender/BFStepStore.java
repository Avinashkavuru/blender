package org.blender.blender;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BFStepStore — V18 SQLite Step History, Object Recipe Registry & Saved Scripts DB.
 */
public class BFStepStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "bf_v18_studio.db";
    private static final int DB_VERSION = 1;

    private static final String TBL_STEPS = "steps";
    private static final String TBL_SCRIPTS = "saved_scripts";

    private static volatile BFStepStore sInstance;

    public static class StepRecord {
        public long id;
        public int stepNum;
        public String batchId;
        public String objName;
        public String command;
        public String status;
        public long createdAt;
    }

    public static class SavedScript {
        public long id;
        public String title;
        public String body;
        public int stepCount;
        public long updatedAt;
    }

    public static BFStepStore getInstance(Context context) {
        if (sInstance == null) {
            synchronized (BFStepStore.class) {
                if (sInstance == null) {
                    sInstance = new BFStepStore(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private BFStepStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS " + TBL_STEPS + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
            + "step_num INTEGER NOT NULL, "
            + "batch_id TEXT, "
            + "obj_name TEXT, "
            + "command TEXT NOT NULL, "
            + "status TEXT, "
            + "created_at INTEGER NOT NULL"
            + ")"
        );
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_steps_obj ON " + TBL_STEPS + " (obj_name)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_steps_num ON " + TBL_STEPS + " (step_num)");

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS " + TBL_SCRIPTS + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
            + "title TEXT NOT NULL, "
            + "script_body TEXT NOT NULL, "
            + "step_count INTEGER NOT NULL, "
            + "updated_at INTEGER NOT NULL"
            + ")"
        );

        seedDefaultScripts(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    private void seedDefaultScripts(SQLiteDatabase db) {
        long now = System.currentTimeMillis();
        insertSeed(
            db,
            "Temple Archway (Golden Hour)",
            "Clear scene\n"
            + "Add plane size 16\n"
            + "Material grass\n"
            + "Add arch width 3.2 height 3.8 depth 0.8 thickness 0.45\n"
            + "Material stone\n"
            + "Add stairs 8 width 2.2 height 0.16 depth 0.30 at 0 -2.4 0\n"
            + "Material marble\n"
            + "Add sphere radius 0.35 at 0 0 2.6\n"
            + "Glow gold 10\n"
            + "Golden hour",
            10,
            now
        );
        insertSeed(
            db,
            "Boolean Cutter + Pipe Studio",
            "Clear scene\n"
            + "Add cube size 2.2\n"
            + "Add bevel 0.08 segments 3\n"
            + "Cut with cylinder radius 0.65\n"
            + "Material wood\n"
            + "Add curved pipe radius 0.18 bend 1.4 angle 90 at 2.2 0 0\n"
            + "Material copper\n"
            + "Studio lights",
            8,
            now - 1000L
        );
        insertSeed(
            db,
            "Glowing Water Courtyard",
            "Clear scene\n"
            + "Add cylinder radius 3.2 height 0.35\n"
            + "Material brick\n"
            + "Add cylinder radius 2.7 height 0.25 at 0 0 0.12\n"
            + "Material water\n"
            + "Add sphere radius 0.45 at 0 0 1.2\n"
            + "Glow cyan 12\n"
            + "Moonlight",
            8,
            now - 2000L
        );
    }

    private void insertSeed(SQLiteDatabase db, String title, String body, int count, long ts) {
        ContentValues cv = new ContentValues();
        cv.put("title", title);
        cv.put("script_body", body);
        cv.put("step_count", count);
        cv.put("updated_at", ts);
        db.insert(TBL_SCRIPTS, null, cv);
    }

    private synchronized int nextStepNumLocked(SQLiteDatabase db) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COALESCE(MAX(step_num), 0) FROM " + TBL_STEPS, null);
            if (c.moveToFirst()) {
                return c.getInt(0) + 1;
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return 1;
    }

    public synchronized long insertStep(String batchId, String objName, String command, String status) {
        SQLiteDatabase db = getWritableDatabase();
        int stepNum = nextStepNumLocked(db);
        ContentValues cv = new ContentValues();
        cv.put("step_num", stepNum);
        cv.put("batch_id", batchId == null ? "" : batchId);
        cv.put("obj_name", objName == null ? "" : objName);
        cv.put("command", command == null ? "" : command.trim());
        cv.put("status", status == null ? "QUEUED" : status);
        cv.put("created_at", System.currentTimeMillis());
        return db.insert(TBL_STEPS, null, cv);
    }

    public synchronized List<Long> insertBatchSteps(String batchId, List<String> commands) {
        List<Long> ids = new ArrayList<>();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            int nextNum = nextStepNumLocked(db);
            long now = System.currentTimeMillis();
            for (int i = 0; i < commands.size(); i++) {
                ContentValues cv = new ContentValues();
                cv.put("step_num", nextNum + i);
                cv.put("batch_id", batchId == null ? "" : batchId);
                cv.put("obj_name", "");
                cv.put("command", commands.get(i).trim());
                cv.put("status", "QUEUED");
                cv.put("created_at", now + i);
                long rowId = db.insert(TBL_STEPS, null, cv);
                ids.add(rowId);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return ids;
    }

    public synchronized void updateStepResult(long stepId, String objName, String status) {
        if (stepId <= 0) {
            return;
        }
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        if (objName != null && !objName.isEmpty()) {
            cv.put("obj_name", objName);
        }
        if (status != null) {
            cv.put("status", status);
        }
        db.update(TBL_STEPS, cv, "id = ?", new String[]{String.valueOf(stepId)});
    }

    public synchronized void updateStepCommand(long stepId, String newCommand) {
        if (stepId <= 0) {
            return;
        }
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("command", newCommand == null ? "" : newCommand.trim());
        cv.put("status", "REBUILDING");
        db.update(TBL_STEPS, cv, "id = ?", new String[]{String.valueOf(stepId)});
    }


    public synchronized int getStepCount(String filter) {
        SQLiteDatabase db = getReadableDatabase();
        String q = filter == null ? "" : filter.trim();
        Cursor c = null;
        try {
            if (q.isEmpty()) {
                c = db.rawQuery("SELECT COUNT(*) FROM " + TBL_STEPS, null);
            } else {
                String like = "%" + q + "%";
                c = db.rawQuery(
                    "SELECT COUNT(*) FROM " + TBL_STEPS
                    + " WHERE CAST(step_num AS TEXT) LIKE ? OR obj_name LIKE ? OR command LIKE ?",
                    new String[]{like, like, like}
                );
            }
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return 0;
    }

    public synchronized List<StepRecord> getStepsPage(String filter, int limit, int offset) {
        List<StepRecord> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String q = filter == null ? "" : filter.trim();
        int safeLim = Math.max(10, Math.min(200, limit));
        int safeOff = Math.max(0, offset);
        String limitClause = safeOff + "," + safeLim;
        Cursor c = null;
        try {
            if (q.isEmpty()) {
                c = db.query(TBL_STEPS, null, null, null, null, null, "id DESC", limitClause);
            } else {
                String like = "%" + q + "%";
                c = db.query(
                    TBL_STEPS,
                    null,
                    "CAST(step_num AS TEXT) LIKE ? OR obj_name LIKE ? OR command LIKE ?",
                    new String[]{like, like, like},
                    null,
                    null,
                    "id DESC",
                    limitClause
                );
            }
            while (c.moveToNext()) {
                StepRecord r = new StepRecord();
                r.id = c.getLong(c.getColumnIndexOrThrow("id"));
                r.stepNum = c.getInt(c.getColumnIndexOrThrow("step_num"));
                r.batchId = c.getString(c.getColumnIndexOrThrow("batch_id"));
                r.objName = c.getString(c.getColumnIndexOrThrow("obj_name"));
                r.command = c.getString(c.getColumnIndexOrThrow("command"));
                r.status = c.getString(c.getColumnIndexOrThrow("status"));
                r.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
                out.add(r);
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public synchronized List<StepRecord> getSteps(String filter, int limit) {
        List<StepRecord> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String q = filter == null ? "" : filter.trim();
        Cursor c = null;
        try {
            if (q.isEmpty()) {
                c = db.query(
                    TBL_STEPS,
                    null,
                    null,
                    null,
                    null,
                    null,
                    "id DESC",
                    String.valueOf(Math.max(10, limit))
                );
            } else {
                String like = "%" + q + "%";
                c = db.query(
                    TBL_STEPS,
                    null,
                    "CAST(step_num AS TEXT) LIKE ? OR obj_name LIKE ? OR command LIKE ?",
                    new String[]{like, like, like},
                    null,
                    null,
                    "id DESC",
                    String.valueOf(Math.max(10, limit))
                );
            }
            while (c.moveToNext()) {
                StepRecord r = new StepRecord();
                r.id = c.getLong(c.getColumnIndexOrThrow("id"));
                r.stepNum = c.getInt(c.getColumnIndexOrThrow("step_num"));
                r.batchId = c.getString(c.getColumnIndexOrThrow("batch_id"));
                r.objName = c.getString(c.getColumnIndexOrThrow("obj_name"));
                r.command = c.getString(c.getColumnIndexOrThrow("command"));
                r.status = c.getString(c.getColumnIndexOrThrow("status"));
                r.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
                out.add(r);
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public synchronized List<String> getRecipeForObject(String objName) {
        List<String> recipe = new ArrayList<>();
        if (objName == null || objName.trim().isEmpty()) {
            return recipe;
        }
        SQLiteDatabase db = getReadableDatabase();
        long minId = 0L;
        Cursor cClear = null;
        try {
            cClear = db.rawQuery(
                "SELECT COALESCE(MAX(id), 0) FROM " + TBL_STEPS
                + " WHERE LOWER(TRIM(command)) IN ('clear scene', 'delete all', 'reset scene', 'new scene')",
                null
            );
            if (cClear.moveToFirst()) {
                minId = cClear.getLong(0);
            }
        } finally {
            if (cClear != null) {
                cClear.close();
            }
        }

        List<String> allForObj = new ArrayList<>();
        Cursor c = null;
        try {
            c = db.query(
                TBL_STEPS,
                new String[]{"command"},
                "LOWER(obj_name) = LOWER(?) AND id > ?",
                new String[]{objName.trim(), String.valueOf(minId)},
                null,
                null,
                "id ASC"
            );
            while (c.moveToNext()) {
                String cmd = c.getString(0);
                if (cmd != null && !cmd.trim().isEmpty()) {
                    allForObj.add(cmd.trim());
                }
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }

        // Start from the latest creation command so rebuilt object never double-moves/scales
        int startIdx = 0;
        for (int i = allForObj.size() - 1; i >= 0; i--) {
            String low = allForObj.get(i).toLowerCase(Locale.US);
            if (low.startsWith("add ") || low.startsWith("create ") || low.startsWith("spawn ")
                    || low.startsWith("make ") || low.startsWith("build ") || low.startsWith("arch")
                    || low.startsWith("stairs") || low.startsWith("curved pipe")) {
                startIdx = i;
                break;
            }
        }
        for (int i = startIdx; i < allForObj.size(); i++) {
            recipe.add(allForObj.get(i));
        }
        return recipe;
    }

    public synchronized void clearAllSteps() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TBL_STEPS, null, null);
    }

    public synchronized long saveScript(String title, String body) {
        String cleanBody = body == null ? "" : body.trim();
        int count = 0;
        String[] lines = cleanBody.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].trim().isEmpty()) {
                count++;
            }
        }
        String cleanTitle = (title == null || title.trim().isEmpty())
            ? ("Script (" + count + " steps)")
            : title.trim();

        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("title", cleanTitle);
        cv.put("script_body", cleanBody);
        cv.put("step_count", count);
        cv.put("updated_at", System.currentTimeMillis());
        return db.insert(TBL_SCRIPTS, null, cv);
    }

    public synchronized List<SavedScript> getAllScripts(String filter) {
        List<SavedScript> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String q = filter == null ? "" : filter.trim();
        Cursor c = null;
        try {
            if (q.isEmpty()) {
                c = db.query(TBL_SCRIPTS, null, null, null, null, null, "updated_at DESC");
            } else {
                String like = "%" + q + "%";
                c = db.query(
                    TBL_SCRIPTS,
                    null,
                    "title LIKE ? OR script_body LIKE ?",
                    new String[]{like, like},
                    null,
                    null,
                    "updated_at DESC"
                );
            }
            while (c.moveToNext()) {
                SavedScript s = new SavedScript();
                s.id = c.getLong(c.getColumnIndexOrThrow("id"));
                s.title = c.getString(c.getColumnIndexOrThrow("title"));
                s.body = c.getString(c.getColumnIndexOrThrow("script_body"));
                s.stepCount = c.getInt(c.getColumnIndexOrThrow("step_count"));
                s.updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"));
                out.add(s);
            }
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public synchronized void deleteScript(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TBL_SCRIPTS, "id = ?", new String[]{String.valueOf(id)});
    }
}
