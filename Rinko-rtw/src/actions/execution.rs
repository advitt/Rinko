use super::{Actions, MAX_BODY, host, id, respond, runtime_context, transport};
use serde::Deserialize;
use serde_json::{Value, json};

const POINT: &str = "rintawa/execution-call/v1";
const INPUT: &str = "dev.rinko.minecraft.request@1";
const OUTPUT: &str = "dev.rinko.minecraft.result@1";
const MAX_ACTIONS: u8 = 4;
const MAX_RUN_MILLIS: u64 = 900_000;

pub(super) struct RunBudget {
    expires: u64,
    actions: u8,
}

#[derive(Deserialize)]
#[serde(
    tag = "method",
    rename_all = "kebab-case",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    Describe,
    Invoke {
        run_id: String,
        call_id: String,
        operation: String,
        input_schema: String,
        input: Value,
    },
}

impl Actions {
    pub(super) fn serve_execution(&mut self) {
        let Some(declaration) = self.execution_declaration else {
            self.execution_declaration = transport::declare_polled(POINT).ok();
            return;
        };
        for _ in 0..4 {
            let Ok(Some(query)) = transport::next_query(declaration) else {
                break;
            };
            let allowed =
                runtime_context::selected_providers("rintawa.execution", 3).is_ok_and(|rows| {
                    matches!(rows.as_slice(), [owner]
                    if owner.instance_id == query.caller.instance_id
                        && owner.component_id == query.caller.component_id
                        && owner.activation == query.caller.activation)
                });
            if !allowed {
                let _ = transport::reply_query(query.handle, None);
                continue;
            }
            if let Err(code) = self.execution_request(query.handle, &query.payload) {
                complete(query.handle, Err(code));
            }
        }
    }

    fn execution_request(&mut self, query: u64, payload: &[u8]) -> Result<(), &'static str> {
        if payload.len() > MAX_BODY as usize {
            return Err("invalid-tool-request");
        }
        match serde_json::from_slice(payload).map_err(|_| "invalid-tool-request")? {
            Request::Describe => {
                let operations = [
                    ("inspect", "read"),
                    ("apply", "effect"),
                    ("status", "read"),
                    ("cancel", "effect"),
                ]
                .map(|(operation, effect)| {
                    json!({
                        "operation": operation, "effect": effect, "inputSchema": INPUT,
                        "outputSchema": OUTPUT, "examples": [],
                        "preconditions": ["Selected Execution; matching active Minecraft binding"],
                        "limits": {"maxValueBytes": MAX_BODY, "sharedOperations": 1},
                    })
                });
                respond(
                    query,
                    Ok(json!({"contract": "rintawa.execution-call@1", "operations": operations})),
                );
            }
            Request::Invoke {
                run_id,
                call_id,
                operation,
                input_schema,
                mut input,
            } => {
                if !id(&run_id)
                    || call_id.is_empty()
                    || call_id.len() > 128
                    || input_schema != INPUT
                {
                    return Err("invalid-tool-request");
                }
                let method = match operation.as_str() {
                    "inspect" => "describe",
                    "apply" => "call",
                    "status" => "status",
                    "cancel" => "cancel",
                    _ => return Err("invalid-tool-request"),
                };
                let fields = input.as_object_mut().ok_or("invalid-tool-request")?;
                let actor = fields.remove("actorId");
                let approved_actor = self
                    .binding
                    .as_ref()
                    .and_then(|binding| binding.approval.actor_id.as_deref());
                if operation != "inspect"
                    && (approved_actor.is_none()
                        || actor.as_ref().and_then(Value::as_str) != approved_actor)
                {
                    return Err("minecraft-actor-not-authorized");
                }
                if fields.insert("method".into(), json!(method)).is_some() {
                    return Err("invalid-tool-request");
                }
                let charged = operation == "apply";
                if charged {
                    let now = host::monotonic_millis().map_err(|_| "unavailable")?;
                    self.execution_budgets
                        .retain(|_, budget| budget.expires > now);
                    if self.execution_budgets.len() >= 64
                        && !self.execution_budgets.contains_key(&run_id)
                    {
                        return Err("minecraft-run-limit");
                    }
                    let budget =
                        self.execution_budgets
                            .entry(run_id.clone())
                            .or_insert(RunBudget {
                                expires: now.saturating_add(MAX_RUN_MILLIS),
                                actions: 0,
                            });
                    if budget.actions >= MAX_ACTIONS {
                        return Err("minecraft-action-limit");
                    }
                }
                let payload = serde_json::to_vec(&input).map_err(|_| "invalid-tool-request")?;
                self.begin(query, &payload)?;
                if charged {
                    self.execution_budgets
                        .get_mut(&run_id)
                        .expect("reserved run budget")
                        .actions += 1;
                }
                self.pending
                    .as_mut()
                    .expect("started HTTP request")
                    .execution_effect = Some(matches!(operation.as_str(), "apply" | "cancel"));
            }
        }
        Ok(())
    }
}

pub(super) fn complete(query: u64, result: Result<Value, &'static str>) {
    let (status, value, error) = match result {
        Ok(value) => ("completed", value, Value::Null),
        Err(
            code @ ("tool-outcome-unknown"
            | "invalid-tool-response"
            | "operation-already-submitted"),
        ) => (
            "unknown",
            Value::Null,
            json!({"code": code, "outcome": "unknown"}),
        ),
        Err(code) => (
            "failed",
            Value::Null,
            json!({"code": code, "outcome": "not-started"}),
        ),
    };
    respond(
        query,
        Ok(json!({
            "status": status, "operation": null, "outputSchema": OUTPUT, "value": value,
            "error": error, "receipt": null, "progress": [], "next": null,
        })),
    );
}
