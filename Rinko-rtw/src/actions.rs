use crate::http_error;
use crate::rintawa::engine::{host, http_request, registration, runtime_context, transport};
use serde::Deserialize;
use serde_json::{Value, json};

#[cfg(feature = "dev")]
mod execution;

const POINT: &str = "rinko/minecraft/actions/v1";
const CONTRACT: &str = "dev.rinko.minecraft.actions";
const MAX_BODY: u32 = 8192;

#[derive(Default)]
pub(crate) struct Actions {
    declaration: Option<u64>,
    binding: Option<Binding>,
    pending: Option<Probe>,
    last: Option<Value>,
    operations: std::collections::VecDeque<Job>,
    #[cfg(feature = "dev")]
    execution_declaration: Option<u64>,
    #[cfg(feature = "dev")]
    uncertain_binding: Option<String>,
    #[cfg(feature = "dev")]
    execution_budgets: std::collections::HashMap<String, execution::RunBudget>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Approval {
    id: String,
    conversation: String,
    bot: String,
    player: String,
    tools: Vec<Value>,
    #[cfg(feature = "dev")]
    actor_id: Option<String>,
}

struct Binding {
    approval: Approval,
    port: u16,
    expires: u64,
}

impl Binding {
    // The approval ID is the Minecraft chat session. Reconnecting creates a new owner.
    fn same_grant(&self, port: u16, next: &Approval, now: u64) -> bool {
        #[cfg(feature = "dev")]
        if self.approval.actor_id != next.actor_id {
            return false;
        }
        now < self.expires
            && self.port == port
            && self.approval.id == next.id
            && self.approval.conversation == next.conversation
            && self.approval.bot == next.bot
            && self.approval.player == next.player
            && self.approval.tools == next.tools
    }
}

// One bounded journal per grant. Keep handles out of model prompts. Only
// the first status read by the planner decides if a later reply is needed.
struct Job {
    id: String,
    tool: String,
    bridge: bool,
    supplies: Vec<&'static str>,
    accepted: bool,
    awaiting_status: bool,
    notify: bool,
}

impl Job {
    fn new(id: &str, tool: &str, args: &Value) -> Self {
        let bridge = tool == "perform_steps"
            && args["steps"].as_str().is_some_and(|steps| {
                steps
                    .split(';')
                    .filter_map(|s| s.split_whitespace().next())
                    .any(|op| op.eq_ignore_ascii_case("bridge"))
            });
        // Retain step positions for partial failures, but only expose known
        // recipe labels to the panel. Never forward raw command strings.
        let supplies = args["steps"]
            .as_str()
            .filter(|s| tool == "perform_steps" && !bridge && s.len() <= 512)
            .and_then(|s| {
                s.split(';')
                    .map(
                        |step| match step.split_whitespace().collect::<Vec<_>>().as_slice() {
                            ["collect", "bed", "1"] => Some("bed"),
                            ["collect", "bed", "2"] => Some("beds"),
                            ["collect", "furnace", "1"] => Some("furnace"),
                            ["collect", "stone_axe" | "stone_pickaxe", "1"] => Some("tool"),
                            ["give", "stone_axe", "1"] => Some("axe"),
                            ["give", "stone_pickaxe", "1"] => Some("pickaxe"),
                            _ => None,
                        },
                    )
                    .collect::<Option<Vec<_>>>()
            })
            .unwrap_or_default();
        Self {
            id: id.into(),
            tool: tool.into(),
            bridge,
            supplies,
            accepted: false,
            awaiting_status: false,
            notify: false,
        }
    }

    fn observe(&mut self, initial: bool, outcome: Option<&Value>) {
        let task = outcome
            .map(|v| &v["result"])
            .filter(|r| r["operationId"] == self.id && r["tool"] == self.tool);
        if initial {
            self.accepted = task.is_some();
            self.awaiting_status =
                task.is_some_and(|r| r["state"] == "running" && r["continuous"] != true);
        } else if self.awaiting_status {
            self.awaiting_status = false;
            // A missing first status still needs follow-up after a confirmed start.
            self.notify = task.is_none_or(|r| r["state"] == "running");
        }
    }
}

struct Probe {
    binding: String,
    query: u64,
    request: u64,
    tool: Option<String>,
    operation: Option<String>,
    status_for: Option<String>,
    report: bool,
    status: Option<u16>,
    body: Vec<u8>,
    #[cfg(feature = "dev")]
    execution_effect: Option<bool>,
}

#[derive(Deserialize)]
#[serde(
    tag = "method",
    rename_all = "lowercase",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Call {
    Describe {
        conversation_id: String,
    },
    Call {
        conversation_id: String,
        binding_id: String,
        operation_id: String,
        name: String,
        arguments: serde_json::Map<String, Value>,
    },
    Status {
        conversation_id: String,
        binding_id: String,
        operation_id: String,
    },
    #[cfg(feature = "dev")]
    Cancel {
        conversation_id: String,
        binding_id: String,
        operation_id: String,
    },
}

pub(crate) fn register() {
    registration::define_contract(CONTRACT, 1, registration::ResolutionPolicy::Single)
        .expect("Minecraft actions contract");
    registration::provide_contract(CONTRACT, 1, &[]).expect("Minecraft actions provider");
}

impl Actions {
    fn known(&self, id: &str) -> bool {
        self.operations.iter().any(|j| j.id == id)
    }

    fn journal(&self) -> Value {
        let watch: Vec<_> = self
            .operations
            .iter()
            .filter(|j| j.notify)
            .map(|j| json!({"operationId":j.id,"name":j.tool,"bridge":j.bridge,"supplies":j.supplies}))
            .collect();
        json!({"lastAction":self.last,"watch":watch})
    }

    #[cfg(feature = "dev")]
    pub(crate) fn chat_actor(&self, conversation: &str, now: u64) -> Option<&str> {
        self.binding
            .as_ref()
            .filter(|binding| {
                now < binding.expires && binding.approval.conversation == conversation
            })
            .and_then(|binding| binding.approval.actor_id.as_deref())
    }

    pub(crate) fn update(
        &mut self,
        port: u16,
        approval: Option<Approval>,
        clear_id: Option<&str>,
    ) -> Result<Value, &'static str> {
        if let Some(approval) = approval {
            let now = host::monotonic_millis().map_err(|_| "unavailable")?;
            #[cfg(feature = "dev")]
            if approval.actor_id.as_deref().is_some_and(|actor| !id(actor)) {
                return Err("invalid-action-approval");
            }
            if !id(&approval.id)
                || !id(&approval.conversation)
                || !id(&approval.bot)
                || approval.player.is_empty()
                || approval.player.len() > 16
                || !approval
                    .player
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
                || approval.tools.is_empty()
                || approval.tools.len() > 8
                || json!(approval.tools).to_string().len() > 4096
                || approval
                    .tools
                    .iter()
                    .any(|tool| tool["name"].as_str().is_none())
            {
                return Err("invalid-action-approval");
            }
            if let Some(binding) = self.binding.as_mut() {
                if binding.same_grant(port, &approval, now) {
                    binding.expires = now.saturating_add(90_000);
                    return Ok(self.journal());
                }
                if binding.approval.id == approval.id && binding.expires > now {
                    return Err("invalid-action-approval");
                }
            }
            self.last = None;
            self.operations.clear();
            self.binding = Some(Binding {
                approval,
                port,
                expires: now.saturating_add(90_000),
            });
        } else if self.binding.as_ref().is_some_and(|binding| {
            binding.port == port && clear_id == Some(binding.approval.id.as_str())
        }) {
            self.binding = None;
            self.last = None;
            self.operations.clear();
        }
        Ok(self.journal())
    }

    pub(crate) fn stop(&mut self) {
        if let Some(probe) = self.pending.take() {
            let _ = http_request::close(probe.request);
        }
    }

    pub(crate) fn tick(&mut self) {
        self.poll();
        #[cfg(feature = "dev")]
        self.serve_execution();
        if self.declaration.is_none() {
            self.declaration = transport::declare_polled(POINT).ok();
        }
        let Some(declaration) = self.declaration else {
            return;
        };
        for _ in 0..4 {
            let Ok(Some(query)) = transport::next_query(declaration) else {
                break;
            };
            let allowed =
                runtime_context::selected_providers("rintawa.narrator", 1).is_ok_and(|rows| {
                    matches!(rows.as_slice(), [principal]
                    if principal.instance_id == query.caller.instance_id
                        && principal.component_id == query.caller.component_id
                        && principal.activation == query.caller.activation)
                });
            if !allowed {
                let _ = transport::reply_query(query.handle, None);
                continue;
            }
            if let Err(error) = self.begin(query.handle, &query.payload) {
                respond(query.handle, Err(error));
            }
        }
    }

    fn begin(&mut self, query: u64, payload: &[u8]) -> Result<(), &'static str> {
        if self.pending.is_some() || payload.len() > MAX_BODY as usize {
            return Err("tool-busy");
        }
        let binding = self
            .binding
            .as_ref()
            .filter(|binding| host::monotonic_millis().is_ok_and(|now| now < binding.expires))
            .ok_or("tool-not-enabled")?;
        let approval = &binding.approval;
        let call: Call = serde_json::from_slice(payload).map_err(|_| "invalid-tool-request")?;
        let (name, arguments, operation, report) = match call {
            Call::Describe { conversation_id } if conversation_id == approval.conversation => {
                (None, json!({"botId": approval.bot}), None, false)
            }
            Call::Status {
                conversation_id,
                binding_id,
                operation_id,
            } if conversation_id == approval.conversation
                && binding_id == approval.id
                && self.known(&operation_id) =>
            {
                (
                    Some("task_status".into()),
                    json!({"operationId": operation_id}),
                    None,
                    false,
                )
            }
            #[cfg(feature = "dev")]
            Call::Cancel {
                conversation_id,
                binding_id,
                operation_id,
            } if conversation_id == approval.conversation
                && binding_id == approval.id
                && self.known(&operation_id) =>
            {
                (
                    Some("cancel_task".into()),
                    json!({"operationId": operation_id}),
                    None,
                    true,
                )
            }
            Call::Call {
                conversation_id,
                binding_id,
                operation_id,
                name,
                mut arguments,
            } if conversation_id == approval.conversation
                && binding_id == approval.id
                && id(&operation_id) =>
            {
                #[cfg(feature = "dev")]
                if self.uncertain_binding.as_deref() == Some(approval.id.as_str()) {
                    return Err("previous-tool-outcome-unknown");
                }
                let tool = approval
                    .tools
                    .iter()
                    .find(|tool| tool["name"].as_str() == Some(&name))
                    .ok_or("tool-not-allowed")?;
                let schema = tool["inputSchema"]["required"]
                    .as_array()
                    .ok_or("invalid-tool-arguments")?;
                if arguments.len() != schema.len()
                    || !schema.iter().all(|key| {
                        key.as_str().is_some_and(|key| {
                            !matches!(key, "botId" | "operationId" | "player")
                                && arguments.contains_key(key)
                        })
                    })
                {
                    return Err("invalid-tool-arguments");
                }
                arguments.insert("botId".into(), json!(approval.bot));
                if tool["bindsRecipient"] == true {
                    arguments.insert("player".into(), json!(approval.player));
                }
                let operation = if tool["startsOperation"] == true {
                    #[cfg(feature = "dev")]
                    if self.known(&operation_id) {
                        return Err("operation-already-submitted");
                    }
                    arguments.insert("operationId".into(), json!(operation_id));
                    Some(operation_id)
                } else {
                    None
                };
                (Some(name), Value::Object(arguments), operation, true)
            }
            _ => return Err("tool-binding-changed"),
        };
        let body =
            json!({"sessionId": approval.id, "name": name.as_deref().unwrap_or("get_bot_state"), "arguments": arguments})
                .to_string();
        let request = http_request::start_with_timeout(
            &http_request::Request {
                method: "POST".into(),
                url: format!("http://127.0.0.1:{}/v1/tools", binding.port),
                headers: vec![
                    http_request::Header {
                        name: "content-type".into(),
                        value: "application/json".into(),
                    },
                    http_request::Header {
                        name: "x-rinko-bridge".into(),
                        value: "1".into(),
                    },
                ],
                body: body.into_bytes(),
                max_response_bytes: MAX_BODY,
            },
            1500,
        )
        .map_err(http_error)?;
        if let Some(operation) = &operation
            && !self.known(operation)
        {
            if self.operations.len() >= 32 {
                self.operations.pop_front();
            }
            self.operations.push_back(Job::new(
                operation,
                name.as_deref().unwrap_or_default(),
                &arguments,
            ));
        }
        let status_for = if name.as_deref() == Some("task_status") {
            arguments["operationId"].as_str().map(str::to_owned)
        } else {
            None
        };
        self.pending = Some(Probe {
            binding: approval.id.clone(),
            query,
            request,
            tool: name,
            operation,
            status_for,
            report,
            status: None,
            body: Vec::new(),
            #[cfg(feature = "dev")]
            execution_effect: None,
        });
        Ok(())
    }

    fn poll(&mut self) {
        let Some(probe) = self.pending.as_mut() else {
            return;
        };
        let result = match http_request::poll(probe.request, MAX_BODY) {
            Ok(http_request::Event::Pending) => return,
            Ok(http_request::Event::Response(head)) => {
                probe.status = Some(head.status);
                return;
            }
            Ok(http_request::Event::Data(bytes)) => {
                probe.body.extend(bytes);
                return;
            }
            Ok(http_request::Event::Completed) if probe.status == Some(200) => {
                serde_json::from_slice::<Value>(&probe.body).map_err(|_| "invalid-tool-response")
            }
            _ => Err(if probe.operation.is_some() {
                "tool-outcome-unknown"
            } else {
                "tool-unavailable"
            }),
        };
        let probe = self.pending.take().unwrap();
        let _ = http_request::close(probe.request);
        let binding = self.binding.as_ref().filter(|binding| {
            binding.approval.id == probe.binding
                && host::monotonic_millis().is_ok_and(|now| now < binding.expires)
        });
        let result = result.and_then(|body| {
            if let Some(error) = body["error"].as_str() {
                if probe.tool.is_none() {
                    return Err("minecraft-state-unavailable");
                }
                let error = error.chars().take(128).collect::<String>();
                return Ok(json!({"error": error}));
            }
            let state = body.get("result").ok_or("invalid-tool-response")?;
            if let Some(name) = &probe.tool {
                Ok(json!({"tool": name, "result": state}))
            } else {
                let approval = &binding.ok_or("tool-binding-changed")?.approval;
                let mut tools = approval.tools.clone();
                for tool in &mut tools {
                    if let Some(fields) = tool.as_object_mut() {
                        fields.remove("startsOperation");
                        fields.remove("bindsRecipient");
                    }
                }
                let mut report = json!({"bindingId": approval.id, "tools": tools, "state": state});
                for (key, bridge_only) in [("lastJobId", false), ("lastBridgeId", true)] {
                    if let Some(job) = self
                        .operations
                        .iter()
                        .rev()
                        .find(|j| j.accepted && (!bridge_only || j.bridge))
                    {
                        report[key] = json!(job.id);
                    }
                }
                Ok(report)
            }
        });
        if binding.is_some()
            && let Some(id) = probe.operation.as_ref().or(probe.status_for.as_ref())
            && let Some(job) = self.operations.iter_mut().find(|j| &j.id == id)
        {
            job.observe(probe.operation.is_some(), result.as_ref().ok());
        }
        if let Some(name) = &probe.tool
            && probe.report
            && binding.is_some()
        {
            self.last = Some(json!({"name": name, "operationId": probe.operation,
                "response": result.as_ref().ok(), "error": result.as_ref().err()}));
        }
        #[cfg(feature = "dev")]
        if let Some(effect) = probe.execution_effect {
            let result = if binding.is_none() {
                Err(if effect {
                    "tool-outcome-unknown"
                } else {
                    "tool-binding-changed"
                })
            } else if effect && matches!(result, Err("tool-unavailable" | "invalid-tool-response"))
            {
                Err("tool-outcome-unknown")
            } else {
                result
            };
            if effect && matches!(result, Err("tool-outcome-unknown")) {
                self.uncertain_binding = Some(probe.binding);
            }
            execution::complete(probe.query, result);
            return;
        }
        respond(probe.query, result);
    }
}

fn respond(query: u64, result: Result<Value, &'static str>) {
    let reply = match result {
        Ok(value) => json!({"ok": true, "value": value}),
        Err(code) => json!({"ok": false, "error": {"code": code}}),
    };
    let _ = transport::reply_query(query, Some(reply.to_string().as_bytes()));
}

#[cfg(test)]
#[test]
fn progress_labels_match_only_complete_known_recipes() {
    let plan = |steps: &str| Job::new("id", "perform_steps", &json!({"steps":steps})).supplies;
    assert_eq!(
        plan("collect furnace 1; collect bed 2"),
        ["furnace", "beds"]
    );
    assert_eq!(
        plan(
            "collect stone_axe 1; give stone_axe 1; collect stone_pickaxe 1; give stone_pickaxe 1; collect bed 2"
        ),
        ["tool", "axe", "tool", "pickaxe", "beds"]
    );
    assert!(plan("collect bed 2; drop red_bed 1").is_empty());
    assert!(plan("collect bed 2; arbitrary text").is_empty());
}

#[cfg(test)]
#[test]
fn only_pending_jobs_need_one_follow_up_within_the_same_grant() {
    let mut actions = Actions::default();
    for (id, first, continuous) in [
        ("slow", "running", false),
        ("instant", "completed", false),
        ("failed", "failed", false),
        ("unknown", "", false),
        ("follow", "running", true),
    ] {
        let tool = if continuous {
            "follow_player"
        } else {
            "perform_steps"
        };
        let mut job = Job::new(id, tool, &json!({"steps":"equip dirt; bridge look 64"}));
        let response = |s: &str| json!({"result":{"operationId":id,"state":s,"tool":tool,"continuous":continuous}});
        job.observe(true, Some(&response("running")));
        assert!(!job.notify);
        job.observe(false, Some(&response(first)).filter(|_| !first.is_empty()));
        job.observe(false, Some(&response("completed")));
        assert_eq!(job.notify, matches!(id, "slow" | "unknown"));
        actions.operations.push_back(job);
    }
    let report = actions.journal();
    assert_eq!(report["watch"].as_array().unwrap().len(), 2);
    assert_eq!(report["watch"][0]["bridge"], true);
    actions.operations.clear();
    assert_eq!(actions.journal()["watch"], json!([]));
}

#[cfg(test)]
#[test]
fn stale_panel_cannot_close_a_replacement_grant() {
    let approval = |session| {
        serde_json::from_value::<Approval>(json!({
            "id":session,"conversation":"chat","bot":"bot","player":"Alex","tools":[]
        }))
        .unwrap()
    };
    let binding = Binding {
        approval: approval("new"),
        port: 8765,
        expires: 100,
    };
    assert!(!binding.same_grant(8765, &approval("old"), 1));
    assert!(binding.same_grant(8765, &approval("new"), 1));
    let mut actions = Actions {
        binding: Some(binding),
        ..Actions::default()
    };
    actions.update(8765, None, Some("old")).unwrap();
    assert!(actions.binding.is_some());
    actions.update(8765, None, Some("new")).unwrap();
    assert!(actions.binding.is_none());
}

fn id(value: &str) -> bool {
    value.len() == 36
        && value.bytes().enumerate().all(|(index, b)| {
            if matches!(index, 8 | 13 | 18 | 23) {
                b == b'-'
            } else {
                b.is_ascii_hexdigit()
            }
        })
}
