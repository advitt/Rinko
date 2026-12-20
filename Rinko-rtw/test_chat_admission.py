import json
import sqlite3
import unittest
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


if __name__ == "__main__":
    unittest.main()
