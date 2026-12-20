"""Align the Rinko output binding with Chat's per-operation admission."""
import json


def enable_expressions(acl, execution_id):
    subject = {"instanceId": execution_id, "componentId": "backend"}
    for row in acl["entries"]:
        if row["subject"] != subject:
            continue
        operations = row["operations"]
        if "publish-expression" in operations:
            return False
        if "finalize" in operations:
            operations.append("publish-expression")
            return True
    raise ValueError("No matching Chat publisher for this Execution instance")


def upgrade_chat(database, execution_id):
    [(item, data)] = database.execute(
        "SELECT item,data FROM properties WHERE name='rintawa.chat.admission' AND version=1"
    ).fetchall()
    acl = json.loads(data)
    if enable_expressions(acl, execution_id):
        acl["revision"] = str(int(acl["revision"]) + 1)
        database.execute(
            "UPDATE properties SET data=? WHERE item=? AND name='rintawa.chat.admission' AND version=1",
            (json.dumps(acl, separators=(",", ":"), sort_keys=True), item),
        )
