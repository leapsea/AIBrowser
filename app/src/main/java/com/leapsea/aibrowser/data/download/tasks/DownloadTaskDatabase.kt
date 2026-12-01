package com.leapsea.aibrowser.data.download.tasks

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build

/**
 * 下载任务使用独立数据库。首发 v1 基线直接保存 URL、目标与每任务请求头，
 * 只包含当前业务字段，不带预发布版本的兼容列或升级分支。
 */
internal class DownloadTaskDatabase(
    context: Context,
    databaseName: String = DATABASE_NAME,
) : SQLiteOpenHelper(context, databaseName, null, VERSION) {
    init {
        // WAL 允许 Provider 查询与 Worker 进度更新并行；NORMAL 在断电安全和写放大间取平衡。
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // Android 禁止通过 execSQL 执行会返回行的 PRAGMA；消费 rawQuery Cursor 才能跨版本工作。
        // 设置型 PRAGMA 在部分 Android SQLite 版本不返回行；moveToFirst 仅用于触发并消费语句。
        db.rawQuery("PRAGMA synchronous=NORMAL", null).use { cursor -> cursor.moveToFirst() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // API 30+ 用连接级 API，避免连接池在 onConfigure 后恢复平台默认 busy_timeout。
            db.execPerConnectionSQL("PRAGMA busy_timeout=5000", null)
        } else {
            db.rawQuery("PRAGMA busy_timeout=5000", null).use { cursor -> cursor.moveToFirst() }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        // URL 与 grant URI 是执行任务的必需载荷，基线用 NOT NULL 阻止半初始化行。
        db.execSQL(
            """
            CREATE TABLE download_tasks (
                task_id TEXT PRIMARY KEY NOT NULL CHECK(length(task_id) = 36),
                url TEXT NOT NULL,
                destination_uri TEXT NOT NULL,
                output_uri TEXT,
                destination_mode TEXT NOT NULL DEFAULT 'DOCUMENT',
                request_headers TEXT NOT NULL DEFAULT '{}',
                parallel_connections INTEGER NOT NULL DEFAULT 2,
                wifi_only INTEGER NOT NULL DEFAULT 0,
                overwrite_existing INTEGER NOT NULL DEFAULT 0,
                display_name TEXT NOT NULL,
                mime_type TEXT,
                status TEXT NOT NULL CHECK(status IN ('QUEUED','RUNNING','COPYING','COMPLETED','FAILED','CANCELLED')),
                bytes_downloaded INTEGER NOT NULL DEFAULT 0 CHECK(bytes_downloaded >= 0),
                total_bytes INTEGER CHECK(total_bytes IS NULL OR total_bytes >= bytes_downloaded),
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                failure_code TEXT,
                partial_possible INTEGER NOT NULL DEFAULT 0 CHECK(partial_possible IN (0, 1)),
                generation INTEGER NOT NULL DEFAULT 1 CHECK(generation >= 1),
                run_token TEXT,
                -- work_id 只用于诊断调度归属，不包含输入 URL 或目标 URI。
                work_id TEXT UNIQUE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_download_tasks_created ON download_tasks(created_at DESC)")
        // 状态索引服务队列上限与管理页过滤，避免任务增长后全表扫描活动项。
        db.execSQL("CREATE INDEX idx_download_tasks_status ON download_tasks(status)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 首发前开发数据可重置，不在生产路径保留 schema 修补或旧载荷解码。
        throw IllegalStateException("不支持下载数据库升级：$oldVersion -> $newVersion，请清除应用数据")
    }

    companion object {
        // 独立文件名隔离下载高频进度写入与浏览器主数据，不代表运行时迁移边界。
        const val DATABASE_NAME = "download_tasks.db"
        const val VERSION = 1
    }
}
