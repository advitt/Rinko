import json
import sqlite3
import unittest
import os
from pathlib import Path
import runpy
import tempfile
from unittest.mock import patch
from zipfile import ZipFile
from chat_admission import enable_expressions, upgrade_chat


class ChatAdmissionTest(unittest.TestCase):
    def test_only_the_existing_publisher_gets_structured_replies(self):
        acl = {"revision": "1", "entries": [
            {"subject": {"instanceId": "execution", "componentId": "backend"},
             "operations": ["capture", "finalize"]},
            {"subject": {"instanceId": "minecraft", "componentId": "panel"},
             "operations": ["allocate"]},
        ]}
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("CREATE TABLE properties(item,name,version,data)")
        db.execute("INSERT INTO properties VALUES(1,'rintawa.chat.admission',1,?)", (json.dumps(acl),))
        upgrade_chat(db, "execution")
        upgrade_chat(db, "execution")
        result = json.loads(db.execute("SELECT data FROM properties").fetchone()[0])
        self.assertEqual(result["revision"], "2")
        self.assertEqual(result["entries"][0]["operations"], ["capture", "finalize", "publish-expression"])
        self.assertEqual(result["entries"][1], acl["entries"][1])

    def test_missing_publisher_is_not_granted_access(self):
        with self.assertRaises(ValueError):
            enable_expressions({"entries": []}, "execution")


class UpgradeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.artifacts = Path(temp.name)
        with patch.dict(os.environ, LOCALAPPDATA=temp.name):
            self.upgrade = runpy.run_path(str(Path(__file__).with_name("upgrade-windows.py")))["upgrade_optional_fields"]
        self.upgrade.__globals__["artifacts"] = self.artifacts
        db = self.db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.executescript("""
            PRAGMA foreign_keys=ON;
            CREATE TABLE property_registry(name,version,schema,PRIMARY KEY(name,version));
            CREATE TRIGGER immutable BEFORE UPDATE ON property_registry
            BEGIN SELECT RAISE(ABORT, 'immutable'); END;
            CREATE TABLE properties(item,name,version,data,PRIMARY KEY(item,name),
                FOREIGN KEY(name,version) REFERENCES property_registry(name,version) ON DELETE RESTRICT);
            INSERT INTO property_registry VALUES('rintawa.chat.conversation',2,'{"properties":{}}');
            INSERT INTO properties VALUES(1,'rintawa.chat.conversation',2,'{"title":"Привет"}');
        """)

    def package(self, required):
        schema = {"properties": {"trash": {"type": "object"}}}
        if required:
            schema["required"] = ["trash"]
        with ZipFile(self.artifacts / "chat.rtw", "w") as archive:
            archive.writestr("world-portability.json", json.dumps({"properties": [
                {"componentId": "backend", "key": "rintawa.chat.conversation@2", "schema": schema}
            ]}))

    def test_compatible_change_preserves_rows_and_is_repeatable(self):
        self.package(False)
        with self.db:
            self.db.execute("BEGIN")
            self.upgrade(self.db)
            self.upgrade(self.db)
        self.assertEqual(self.db.execute("SELECT data FROM properties").fetchall(), [('{"title":"Привет"}',)])
        self.assertIn('"trash"', self.db.execute("SELECT schema FROM property_registry").fetchone()[0])
        self.assertFalse(self.db.execute("PRAGMA foreign_key_check").fetchall())

    def test_required_field_rejected_before_modifying_rows(self):
        self.package(True)
        with self.assertRaises(ValueError), self.db:
            self.upgrade(self.db)
        self.assertEqual(self.db.execute("SELECT schema FROM property_registry").fetchone()[0], '{"properties":{}}')


if __name__ == "__main__":
    unittest.main()
