/* =====================================================================
   Read-only migration inspection for racvergitxari.ge (SQL Server).
   Same checks as `migrate_mssql_to_pg.py inspect`, for running in DBeaver.

   - Only SELECTs. No INSERT/UPDATE/DELETE/DDL, no temp tables.
   - Returns metadata and aggregates only: no message text, names,
     phone numbers or addresses. Safe to copy into a chat or file.
   - Run with the connection's database set to untold_things.
   Three result sets: 1 schema vs. mapping, 2 data checks, 3 other objects.
   ===================================================================== */

SET NOCOUNT ON;
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;


/* ---- 1. Every table/column in the database vs. what the migration copies.
        status: ok | NOT MIGRATED (would block the copy) | MISSING IN SOURCE */
WITH expected (table_name, column_name) AS (
    SELECT * FROM (VALUES
        ('untold_message', 'id'), ('untold_message', 'message_to'), ('untold_message', 'message'),
        ('untold_message', 'timestamp'), ('untold_message', 'likes'), ('untold_message', 'shares'),
        ('untold_message', 'message_status'),
        ('product', 'id'), ('product', 'name'), ('product', 'description'), ('product', 'price'),
        ('product', 'category'),
        ('orders', 'id'), ('orders', 'name'), ('orders', 'phone_number'), ('orders', 'address'),
        ('orders', 'city'), ('orders', 'bought_products')
    ) v (table_name, column_name)
),
actual AS (
    SELECT c.TABLE_SCHEMA AS schema_name, c.TABLE_NAME AS table_name, c.COLUMN_NAME AS column_name,
           c.DATA_TYPE + CASE WHEN c.CHARACTER_MAXIMUM_LENGTH = -1 THEN '(max)'
                              WHEN c.CHARACTER_MAXIMUM_LENGTH IS NOT NULL
                                   THEN '(' + CAST(c.CHARACTER_MAXIMUM_LENGTH AS VARCHAR(10)) + ')'
                              ELSE '' END AS data_type,
           c.IS_NULLABLE AS nullable, c.COLLATION_NAME AS collation
    FROM INFORMATION_SCHEMA.COLUMNS c
    JOIN INFORMATION_SCHEMA.TABLES t
      ON t.TABLE_SCHEMA = c.TABLE_SCHEMA AND t.TABLE_NAME = c.TABLE_NAME
    WHERE t.TABLE_TYPE = 'BASE TABLE'
)
SELECT COALESCE(a.schema_name, 'dbo')        AS schema_name,
       COALESCE(a.table_name, e.table_name)   AS table_name,
       COALESCE(a.column_name, e.column_name) AS column_name,
       a.data_type, a.nullable, a.collation,
       CASE WHEN a.column_name IS NULL THEN 'MISSING IN SOURCE'
            WHEN e.column_name IS NULL THEN 'NOT MIGRATED'
            WHEN a.schema_name <> 'dbo' THEN 'NOT MIGRATED (schema ' + a.schema_name + ')'
            ELSE 'ok' END AS status
FROM actual a
FULL JOIN expected e
  ON a.table_name = e.table_name AND a.column_name = e.column_name AND a.schema_name = 'dbo'
ORDER BY CASE WHEN a.column_name IS NULL OR e.column_name IS NULL THEN 0 ELSE 1 END,
         2, 3;


/* ---- 2. Data checks: counts, id ranges, value domains, things Postgres would reject.
        verdict: ok | info | BLOCKER | CHECK */
SELECT check_name, value,
       CASE
         WHEN check_name LIKE '%NUL characters%'         AND value <> '0' THEN 'BLOCKER'
         WHEN check_name LIKE '%status outside 0-2%'      AND value <> '0' THEN 'BLOCKER'
         WHEN check_name LIKE '%unknown category%'        AND value <> '0' THEN 'BLOCKER'
         WHEN check_name LIKE '%longer than 255%'         AND value <> '0' THEN 'BLOCKER'
         WHEN check_name LIKE '%invalid JSON%'            AND value <> '0' THEN 'CHECK'
         WHEN check_name LIKE '%NULL%'                    AND value <> '0' THEN 'CHECK'
         WHEN check_name LIKE '%already ''?''%'           AND value <> '0' THEN 'info (lost on SQL Server)'
         WHEN check_name LIKE '%NUL characters%' OR check_name LIKE '%outside%' OR check_name LIKE '%unknown%'
           OR check_name LIKE '%longer%' OR check_name LIKE '%invalid%' OR check_name LIKE '%NULL%'
           OR check_name LIKE '%already%' THEN 'ok'
         ELSE 'info'
       END AS verdict
FROM (
    SELECT 'server: SQL Server version' AS check_name,
           CAST(SERVERPROPERTY('ProductVersion') AS NVARCHAR(50)) + ' ' + CAST(SERVERPROPERTY('Edition') AS NVARCHAR(100)) AS value
    UNION ALL SELECT 'server: database / collation', DB_NAME() + ' / ' + CAST(DATABASEPROPERTYEX(DB_NAME(), 'Collation') AS NVARCHAR(100))

    -- untold_message
    UNION ALL SELECT 'untold_message: rows',            CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message
    UNION ALL SELECT 'untold_message: min / max id',    CAST(MIN(id) AS NVARCHAR(30)) + ' / ' + CAST(MAX(id) AS NVARCHAR(30)) FROM dbo.untold_message
    UNION ALL SELECT 'untold_message: status 0 PENDING',  CAST(SUM(CASE WHEN message_status = 0 THEN 1 ELSE 0 END) AS NVARCHAR(30)) FROM dbo.untold_message
    UNION ALL SELECT 'untold_message: status 1 APPROVED', CAST(SUM(CASE WHEN message_status = 1 THEN 1 ELSE 0 END) AS NVARCHAR(30)) FROM dbo.untold_message
    UNION ALL SELECT 'untold_message: status 2 REJECTED', CAST(SUM(CASE WHEN message_status = 2 THEN 1 ELSE 0 END) AS NVARCHAR(30)) FROM dbo.untold_message
    UNION ALL SELECT 'untold_message: status outside 0-2 (non-NULL)', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message WHERE message_status NOT BETWEEN 0 AND 2
    UNION ALL SELECT 'untold_message: status NULL',     CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message WHERE message_status IS NULL
    UNION ALL SELECT 'untold_message: timestamp NULL',  CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message WHERE [timestamp] IS NULL
    UNION ALL SELECT 'untold_message: likes/shares NULL', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message WHERE likes IS NULL OR shares IS NULL
    UNION ALL SELECT 'untold_message: first / last message date (UTC)',
           CONVERT(NVARCHAR(19), DATEADD(SECOND, MIN([timestamp]) / 1000, '1970-01-01'), 120) + ' / ' +
           CONVERT(NVARCHAR(19), DATEADD(SECOND, MAX([timestamp]) / 1000, '1970-01-01'), 120)
           FROM dbo.untold_message WHERE [timestamp] BETWEEN 0 AND 4102444800000
    UNION ALL SELECT 'untold_message: timestamp outside 1970-2100 (non-NULL)', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message WHERE [timestamp] NOT BETWEEN 0 AND 4102444800000
    UNION ALL SELECT 'untold_message: max length message_to / message',
           CAST(MAX(LEN(message_to)) AS NVARCHAR(10)) + ' / ' + CAST(MAX(LEN(message)) AS NVARCHAR(10)) FROM dbo.untold_message
    UNION ALL SELECT 'untold_message: text longer than 255', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message WHERE LEN(message_to) > 255 OR LEN(message) > 255
    UNION ALL SELECT 'untold_message: NUL characters', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.untold_message
           WHERE CHARINDEX(NCHAR(0) COLLATE Latin1_General_BIN2, message_to COLLATE Latin1_General_BIN2) > 0
              OR CHARINDEX(NCHAR(0) COLLATE Latin1_General_BIN2, message    COLLATE Latin1_General_BIN2) > 0

    -- product
    UNION ALL SELECT 'product: rows',            CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.product
    UNION ALL SELECT 'product: min / max id',    CAST(MIN(id) AS NVARCHAR(30)) + ' / ' + CAST(MAX(id) AS NVARCHAR(30)) FROM dbo.product
    UNION ALL SELECT 'product: unknown category (non-NULL)', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.product WHERE category NOT IN ('CLOTHING', 'ACCESSORIES')
    UNION ALL SELECT 'product: text longer than 255', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.product WHERE LEN(name) > 255 OR LEN(description) > 255
    UNION ALL SELECT 'product: NUL characters', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.product
           WHERE CHARINDEX(CHAR(0) COLLATE Latin1_General_BIN2, name COLLATE Latin1_General_BIN2) > 0
              OR CHARINDEX(CHAR(0) COLLATE Latin1_General_BIN2, description COLLATE Latin1_General_BIN2) > 0
    UNION ALL SELECT 'product: name/description already ''?''', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.product WHERE name LIKE '%??%' OR description LIKE '%??%'

    -- orders
    UNION ALL SELECT 'orders: rows',            CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.orders
    UNION ALL SELECT 'orders: min / max id',    CAST(MIN(id) AS NVARCHAR(30)) + ' / ' + CAST(MAX(id) AS NVARCHAR(30)) FROM dbo.orders
    UNION ALL SELECT 'orders: bought_products invalid JSON', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.orders WHERE bought_products IS NOT NULL AND ISJSON(bought_products) = 0
    UNION ALL SELECT 'orders: bought_products NULL', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.orders WHERE bought_products IS NULL
    UNION ALL SELECT 'orders: text longer than 255', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.orders
           WHERE LEN(name) > 255 OR LEN(phone_number) > 255 OR LEN(address) > 255 OR LEN(city) > 255
    UNION ALL SELECT 'orders: NUL characters', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.orders
           WHERE CHARINDEX(CHAR(0) COLLATE Latin1_General_BIN2, CONCAT(name, phone_number, address, city) COLLATE Latin1_General_BIN2) > 0
              OR CHARINDEX(NCHAR(0) COLLATE Latin1_General_BIN2, bought_products COLLATE Latin1_General_BIN2) > 0
    UNION ALL SELECT 'orders: name/address/city already ''?''', CAST(COUNT(*) AS NVARCHAR(30)) FROM dbo.orders
           WHERE name LIKE '%??%' OR address LIKE '%??%' OR city LIKE '%??%'
) checks;


/* ---- 3. Everything else in the database: row counts of ALL tables, plus views,
        procedures, functions and triggers (which the migration does not carry over). */
SELECT s.name AS schema_name, o.name AS object_name, o.type_desc AS object_type,
       CASE WHEN o.type = 'U' THEN CAST(SUM(p.rows) AS NVARCHAR(30)) END AS row_count
FROM sys.objects o
JOIN sys.schemas s ON s.schema_id = o.schema_id
LEFT JOIN sys.partitions p ON p.object_id = o.object_id AND p.index_id IN (0, 1)
WHERE o.is_ms_shipped = 0
  AND o.type IN ('U', 'V', 'P', 'FN', 'IF', 'TF', 'TR', 'SQ')
GROUP BY s.name, o.name, o.type_desc, o.type
ORDER BY o.type_desc, s.name, o.name;
