use serde::{Deserialize, Serialize};
use std::cell::RefCell;

mod actions;
#[cfg(feature = "dev")]
mod releases;
#[cfg(all(feature = "dev", not(feature = "hub-standalone")))]
mod install;

#[cfg(feature = "dev")]
wit_bindgen::generate!({
    path: "../references/rintawa-native23/crates/extension-engine/wit",
    world: "task-runtime-plugin",
});

#[cfg(not(feature = "dev"))]
wit_bindgen::generate!({
    path: "../references/rtwKit/wit",
    world: "task-runtime-plugin",
});

use rintawa::engine::{
    host, http_request, registration, runtime_context, runtime_tasks, transport,
};

const POINT: &str = "rinko/minecraft/status/v1";
const INBOX_POINT: &str = "rinko/minecraft/inbox/v1";
const INBOX_CONTRACT: &str = "dev.rinko.minecraft.inbox";
const CHAT_VIEW_POINT: &str = "rinko/minecraft/chat-view/v1";
const MAX_BODY: u32 = 48 * 1024;

#[derive(Default)]
struct State {
    declaration: Option<u64>,
    inbox_declaration: Option<u64>,
    chat_view_declaration: Option<u64>,
    chat_views: Vec<ChatView>,
    inbox: Option<CachedInbox>,
    lease: Option<SessionLease>,
    // Orbit drops a drawer's ViewState when it is closed. Keep the last
    // checkpoint only in this world's backend, never in another world.
    panel_state: Option<serde_json::Value>,
    actions: actions::Actions,
    pending: Vec<Probe>,
    #[cfg(feature = "dev")]
    releases: releases::Feed,
    #[cfg(all(feature = "dev", not(feature = "hub-standalone")))]
    installer: install::Installer,
}

struct CachedInbox {
    session: Option<String>,
    conversation: String,
    payload: Vec<u8>,
    expires: u64,
}

// A backgrounded WebView can suspend its JS timers for a minute. Bridge
// that pause without ever reopening a stopped/replaced Minecraft session.
struct SessionLease {
    session: String,
    player: String,
    port: u16,
    next: u64,
    until: u64,
}

impl SessionLease {
    fn new(session: String, player: String, port: u16, now: u64) -> Self {
        Self {session, player, port, next: now.saturating_add(6000), until: now.saturating_add(75_000)}
    }

    fn heartbeat(&mut self, now: u64) -> Option<Vec<u8>> {
        if now < self.next || now >= self.until { return None; }
        self.next = now.saturating_add(6000);
        // No prompt or gesture acknowledgements. Only the UI consumes events.
        Some(serde_json::json!({"player":self.player,"sessionId":self.session}).to_string().into_bytes())
    }
}

struct ChatView {
    id: String,
    selection: ChatSelection,
    touched: u64,
    focus: Option<u64>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Presence {
    #[cfg(feature = "dev")]
    resolve: Option<String>,
    view: String,
    selection: Option<ChatSelection>,
    #[serde(default)]
    focus: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ChatSelection {
    conversation: String,
    title: String,
    character: String,
}

struct Probe {
    query: Option<u64>,
    heartbeat: Option<String>,
    request: u64,
    kind: Kind,
    status: Option<u16>,
    body: Vec<u8>,
    inbox_binding: Option<InboxBinding>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Check {
    port: u16,
    chat: Option<serde_json::Value>,
    inbox: Option<String>,
    tools: Option<serde_json::Value>,
    inbox_binding: Option<InboxBinding>,
    #[serde(default)]
    clear_inbox: bool,
    clear_inbox_id: Option<String>,
    action_approval: Option<actions::Approval>,
    #[serde(default)]
    clear_actions: bool,
    clear_action_id: Option<String>,
    #[serde(default)]
    active_chat: bool,
    #[serde(default)]
    read_panel: bool,
    save_panel: Option<serde_json::Value>,
    #[cfg(all(feature = "dev", not(feature = "hub-standalone")))]
    install: Option<install::Operation>,
    #[cfg(feature = "dev")]
    open_installer: Option<InstallerRequest>,
    #[cfg(feature = "dev")]
    github: Option<releases::Operation>,
}

#[cfg(feature = "dev")]
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct InstallerRequest {
    version: String,
    colors: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct InboxBinding {
    conversation: String,
    head: String,
    session: Option<String>,
    gesture: Option<String>,
}

#[derive(Clone, Copy)]
enum Kind {
    Status,
    Chat,
    Inbox,
    Tools,
    #[cfg(feature = "dev")]
    Installer,
}

#[derive(Deserialize, Serialize)]
struct Prompt {
    id: String,
    text: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Inbox {
    messages: Vec<Prompt>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    supports_history: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    history_before: Option<String>,
    #[cfg(feature = "dev")]
    #[serde(default, skip_serializing_if = "Option::is_none")]
    gesture: Option<Gesture>,
}

#[cfg(feature = "dev")]
#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Gesture {
    id: String,
    bot_id: String,
    conversation_id: String,
    kind: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    zone: Option<String>,
    #[serde(rename = "type", skip_serializing_if = "Option::is_none")]
    contact_type: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    result: Option<String>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Status {
    protocol_version: u32,
    bots: Vec<Bot>,
    #[serde(default)]
    players: Vec<String>,
    #[serde(default)]
    control_enabled: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    saved_bot: Option<Bot>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    server_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    mod_version: Option<String>,
}

#[derive(Deserialize, Serialize)]
struct Bot {
    id: String,
    name: String,
    #[serde(rename = "boundConversation", default, skip_serializing_if = "Option::is_none")]
    bound_conversation: Option<String>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::new(State::default());
}

struct Bridge;

impl exports::rintawa::engine::guest::Guest for Bridge {
    fn register() {
        registration::define_contract(INBOX_CONTRACT, 1, registration::ResolutionPolicy::Single)
            .expect("Minecraft inbox contract");
        registration::provide_contract(INBOX_CONTRACT, 1, &[]).expect("Minecraft inbox provider");
        actions::register();
    }

    fn start() {
        runtime_tasks::spawn_periodic(20).expect("background-task permission");
    }

    fn stop() {
        STATE.with_borrow_mut(|state| {
            for probe in state.pending.drain(..) {
                let _ = http_request::close(probe.request);
            }
            state.actions.stop();
            *state = State::default();
        });
    }
}

impl exports::rintawa::engine::task_handler::Guest for Bridge {
    fn on_task(_: u64) {
        let Ok(context) = runtime_context::current() else {
            return;
        };
        STATE.with_borrow_mut(|state| {
            let (inbox, lease) = (&mut state.inbox, &mut state.lease);
            state.pending.retain_mut(|probe| probe.poll(inbox, lease));
            state.keep_alive();
            state.serve_inbox();
            state.serve_chat_views();
            state.actions.tick();
            #[cfg(feature = "dev")]
            {
                state.releases.tick();
                #[cfg(not(feature = "hub-standalone"))]
                state.installer.tick();
            }
            if state.declaration.is_none() {
                state.declaration = transport::declare_polled(POINT).ok();
            }
            let Some(declaration) = state.declaration else {
                return;
            };
            for _ in 0..4 {
                let Ok(Some(query)) = transport::next_query(declaration) else {
                    break;
                };
                if query.caller.instance_id != context.principal.instance_id
                    || query.caller.component_id != "panel"
                {
                    let _ = transport::reply_query(query.handle, None);
                    continue;
                }
                if let Err(reason) = state.begin(query.handle, &query.payload) {
                    reply(query.handle, Err(reason));
                }
            }
        });
    }
}

impl State {
    fn keep_alive(&mut self) {
        let Some(lease) = self.lease.as_mut() else { return };
        let Ok(now) = host::monotonic_millis() else { return };
        if now >= lease.until {
            self.lease = None;
            return;
        }
        if self.pending.len() >= 7 || self.pending.iter().any(|p| p.heartbeat.is_some()) {
            return;
        }
        if let Some(body) = lease.heartbeat(now) {
            let (session, port) = (lease.session.clone(), lease.port);
            let _ = self.send(None, port, Kind::Inbox, "inbox", body, None, Some(session));
        }
    }

    fn serve_chat_views(&mut self) {
        if self.chat_view_declaration.is_none() {
            self.chat_view_declaration = transport::declare_polled(CHAT_VIEW_POINT).ok();
        }
        let Some(declaration) = self.chat_view_declaration else {
            return;
        };
        let Ok(now) = host::monotonic_millis() else {
            return;
        };
        self.chat_views
            .retain(|view| now.saturating_sub(view.touched) < 90_000);
        for _ in 0..4 {
            let Ok(Some(query)) = transport::next_query(declaration) else {
                break;
            };
            if !chat_ui(&query.caller) || query.payload.len() > 4096 {
                let _ = transport::reply_query(query.handle, None);
                continue;
            }
            let Ok(presence) = serde_json::from_slice::<Presence>(&query.payload) else {
                reply(query.handle, Err("invalid-chat-view"));
                continue;
            };
            if presence.view.len() != 36
                || presence.selection.as_ref().is_some_and(|selection| {
                    selection.conversation.len() != 36
                        || selection.title.len() > 256
                        || selection.character.len() > 1024
                })
            {
                reply(query.handle, Err("invalid-chat-view"));
                continue;
            }
            #[cfg(feature = "dev")]
            if let Some(conversation) = presence.resolve {
                let actor = self.inbox.as_ref()
                    .filter(|inbox| inbox.expires > now && inbox.conversation == conversation)
                    .and_then(|_| self.actions.chat_actor(&conversation, now));
                reply(query.handle, Ok(serde_json::json!({"actorId": actor})));
                continue;
            }
            let index = self
                .chat_views
                .iter()
                .position(|view| view.id == presence.view);
            let previous = index.map(|index| self.chat_views.remove(index));
            if let Some(selection) = presence.selection {
                if self.chat_views.len() >= 16 {
                    self.chat_views.remove(0);
                }
                let focus = if presence.focus {
                    Some(now)
                } else {
                    previous.and_then(|view| view.focus)
                };
                self.chat_views.push(ChatView {
                    id: presence.view,
                    selection,
                    touched: now,
                    focus,
                });
            }
            reply(query.handle, Ok(serde_json::json!({"registered": true})));
        }
    }

    fn active_chat(&self) -> Result<serde_json::Value, &'static str> {
        let Some(first) = self.chat_views.first() else {
            return Err("no-open-chat");
        };
        let selected = if self
            .chat_views
            .iter()
            .all(|view| view.selection.conversation == first.selection.conversation)
        {
            first
        } else {
            self.chat_views
                .iter()
                .filter_map(|view| view.focus.map(|focus| (focus, view)))
                .max_by_key(|(focus, _)| *focus)
                .map(|(_, view)| view)
                .ok_or("multiple-open-chats")?
        };
        Ok(serde_json::json!({"chat": selected.selection}))
    }

    fn serve_inbox(&mut self) {
        if self.inbox_declaration.is_none() {
            self.inbox_declaration = transport::declare_polled(INBOX_POINT).ok();
        }
        let Some(declaration) = self.inbox_declaration else {
            return;
        };
        for _ in 0..4 {
            let Ok(Some(query)) = transport::next_query(declaration) else {
                break;
            };
            let payload = if chat_ui(&query.caller) {
                self.inbox
                    .as_ref()
                    .filter(|inbox| {
                        query.payload == inbox.conversation.as_bytes()
                            && host::monotonic_millis().is_ok_and(|now| now < inbox.expires)
                    })
                    .map(|inbox| inbox.payload.as_slice())
            } else {
                None
            };
            let _ = transport::reply_query(query.handle, payload);
        }
    }

    fn begin(&mut self, query: u64, payload: &[u8]) -> Result<(), &'static str> {
        let check: Check = serde_json::from_slice(payload).map_err(|_| "invalid-port")?;
        #[cfg(all(feature = "dev", not(feature = "hub-standalone")))]
        if let Some(op) = check.install {
            reply(query, self.installer.handle(op, &self.releases));
            return Ok(());
        }
        #[cfg(feature = "dev")]
        if let Some(op) = check.github {
            reply(query, self.releases.handle(op));
            return Ok(());
        }
        if check.port == 0 {
            return Err("invalid-port");
        }
        if check.read_panel {
            reply(query, Ok(serde_json::json!({"state":self.panel_state})));
            return Ok(());
        }
        if let Some(state) = check.save_panel {
            if !state.is_object() || state.to_string().len() > 1024 {
                return Err("invalid-panel-state");
            }
            self.panel_state = Some(state);
            reply(query, Ok(serde_json::json!({"saved":true})));
            return Ok(());
        }
        if check.active_chat {
            reply(query, self.active_chat());
            return Ok(());
        }
        if check.action_approval.is_some() || check.clear_actions {
            reply(
                query,
                self.actions.update(check.port, check.action_approval, check.clear_action_id.as_deref()),
            );
            return Ok(());
        }
        if check.clear_inbox {
            if self.lease.as_ref().is_some_and(|l| Some(&l.session) == check.clear_inbox_id.as_ref()) {
                self.lease = None;
            }
            if self.inbox.as_ref().is_some_and(|inbox| inbox.session == check.clear_inbox_id) {
                self.inbox = None;
            }
            for probe in &mut self.pending {
                if probe.inbox_binding.as_ref().is_some_and(|b| b.session == check.clear_inbox_id) {
                    probe.inbox_binding = None;
                }
            }
            reply(query, Ok(serde_json::json!({"cleared": true})));
            return Ok(());
        }
        if self.pending.len() >= 8 {
            return Err("busy");
        }
        if check.inbox_binding.as_ref().is_some_and(|binding| {
            check.inbox.is_none() || binding.conversation.len() != 36 || binding.head.len() > 36
                || binding.gesture.as_ref().is_some_and(|id| id.len() != 36)
                || binding.session.as_ref().is_some_and(|id| id.len() != 36)
        }) {
            return Err("invalid-inbox-binding");
        }
        // The running desktop installer can only restore its own window.
        // No command, path, installation plan or URL crosses this boundary.
        #[cfg(feature = "dev")]
        if let Some(open) = check.open_installer {
            if check.port != 18765 || open.version.len() > 48
                || !open.version.as_bytes().first().is_some_and(u8::is_ascii_digit)
                || !open.version.bytes().all(|b| b.is_ascii_alphanumeric() || b".-+".contains(&b))
                || (!open.colors.is_empty() && open.colors.len() != 88)
                || !open.colors.bytes().all(|b| b.is_ascii_hexdigit() || b"RL|".contains(&b))
                || check.chat.is_some() || check.inbox.is_some() || check.tools.is_some() || check.inbox_binding.is_some()
            {
                return Err("invalid-request");
            }
            let body=serde_json::to_vec(&open).map_err(|_|"invalid-request")?;
            return self.send(Some(query),check.port,Kind::Installer,"open-installer",body,None,None);
        }
        if let (Some(player), Some(session), Ok(now)) = (
            check.inbox.as_ref(),
            check.inbox_binding.as_ref().and_then(|b| b.session.as_ref()),
            host::monotonic_millis(),
        ) {
            if !player.is_empty() && player.len() <= 16 && player.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_') {
                self.lease = Some(SessionLease::new(session.clone(), player.clone(), check.port, now));
            }
        }
        let (kind, path, body) = match (check.chat, check.inbox, check.tools) {
            (Some(chat), None, None) => (Kind::Chat, "chat", chat.to_string().into_bytes()),
            (None, Some(player), None) => (
                Kind::Inbox,
                "inbox",
                serde_json::json!({
                    "player": player,
                    "sessionId": check.inbox_binding.as_ref().and_then(|b| b.session.as_ref()),
                    "gestureAck": check.inbox_binding.as_ref().and_then(|b| b.gesture.as_ref()),
                    "ack": check.inbox_binding.as_ref().map(|b| &b.head).filter(|s| !s.is_empty())
                })
                    .to_string()
                    .into_bytes(),
            ),
            (None, None, Some(tools)) if tools.is_object() => {
                (Kind::Tools, "tools", tools.to_string().into_bytes())
            }
            (None, None, None) => (Kind::Status, "status", vec![]),
            _ => return Err("invalid-request"),
        };
        self.send(Some(query), check.port, kind, path, body, check.inbox_binding, None)
    }

    fn send(&mut self, query: Option<u64>, port: u16, kind: Kind, path: &str, body: Vec<u8>,
            inbox_binding: Option<InboxBinding>, heartbeat: Option<String>) -> Result<(), &'static str> {
        if body.len() > 48 * 1024 {
            return Err("message-too-large");
        }
        let (method, headers) = if matches!(kind, Kind::Status) {
            ("GET", vec![])
        } else {
            (
                "POST",
                vec![
                    http_request::Header {
                        name: "content-type".into(),
                        value: "application/json".into(),
                    },
                    http_request::Header {
                        name: "x-rinko-bridge".into(),
                        value: "1".into(),
                    },
                ],
            )
        };
        let request = http_request::start_with_timeout(
            &http_request::Request {
                method: method.into(),
                url: format!("http://127.0.0.1:{port}/v1/{path}"),
                headers,
                body,
                max_response_bytes: MAX_BODY,
            },
            2500,
        )
        .map_err(http_error)?;
        self.pending.push(Probe {
            query,
            heartbeat,
            request,
            kind,
            status: None,
            body: Vec::new(),
            inbox_binding,
        });
        Ok(())
    }
}

impl Probe {
    fn poll(&mut self, cache: &mut Option<CachedInbox>, lease: &mut Option<SessionLease>) -> bool {
        let result = match http_request::poll(self.request, MAX_BODY) {
            Ok(http_request::Event::Pending) => return true,
            Ok(http_request::Event::Response(head)) => {
                self.status = Some(head.status);
                return true;
            }
            Ok(http_request::Event::Data(bytes)) => {
                self.body.extend(bytes);
                return true;
            }
            Ok(http_request::Event::Completed) => self.decode(),
            Ok(http_request::Event::Failed(error)) | Err(error) => Err(http_error(error)),
        };
        let _ = http_request::close(self.request);
        let owner = self.heartbeat.as_ref().or_else(|| self.inbox_binding.as_ref()?.session.as_ref());
        if self.status == Some(410) && lease.as_ref().is_some_and(|l| Some(&l.session) == owner) {
            *lease = None;
        }
        let Some(query) = self.query else { return false };
        if let Some(binding) = self.inbox_binding.take() {
            *cache = result.as_ref().ok().and_then(|value| {
                let messages = value["messages"].as_array()?;
                let after = messages
                    .iter()
                    .position(|item| item["id"].as_str() == Some(&binding.head))
                    .map_or(0, |position| position + 1);
                Some(CachedInbox {
                    session: binding.session,
                    conversation: binding.conversation,
                    payload: serde_json::to_vec(
                        &serde_json::json!({ "messages": &messages[after..] }),
                    )
                    .ok()?,
                    expires: host::monotonic_millis().ok()?.saturating_add(90_000),
                })
            });
        }
        reply(query, result);
        false
    }

    fn decode(&self) -> Result<serde_json::Value, &'static str> {
        #[cfg(feature = "dev")]
        if matches!(self.kind, Kind::Installer) {
            return match self.status {
                Some(200) if self.body == b"rinko-setup-opened" => Ok(serde_json::json!({"opened":true})),
                Some(409 | 422) => Err("installer-version"),
                _ => Err("installer-unavailable"),
            };
        }
        if self.status == Some(503) {
            return Err("unreachable");
        }
        if matches!(self.kind, Kind::Chat) && self.status == Some(409) {
            return Err("player-offline");
        }
        if matches!(self.kind, Kind::Chat) && self.status == Some(422) {
            return Err("binding-unavailable");
        }
        match self.status {
            Some(410) => return Err("stale-session"),
            Some(412) => return Err("binding-changed"),
            Some(423) => return Err("pending-messages"),
            _ => {}
        }
        if self.status != Some(200) {
            return Err("unexpected-http-status");
        }
        if matches!(self.kind, Kind::Tools) {
            return serde_json::from_slice(&self.body).map_err(|_| "invalid-response");
        }
        if matches!(self.kind, Kind::Inbox) {
            let inbox: Inbox =
                serde_json::from_slice(&self.body).map_err(|_| "invalid-response")?;
            let mut response = serde_json::to_value(inbox).map_err(|_| "invalid-response")?;
            #[cfg(feature = "dev")]
            if let Some(gesture) = response.get_mut("gesture") {
                // Template slots become unique instance IDs when Core creates a World.
                let context = runtime_context::current().map_err(|_| "missing-runtime-context")?;
                gesture["source"] = serde_json::Value::String(context.principal.instance_id);
            }
            return Ok(response);
        }
        if matches!(self.kind, Kind::Chat) {
            let body: serde_json::Value =
                serde_json::from_slice(&self.body).map_err(|_| "invalid-response")?;
            return if body.get("delivered").and_then(serde_json::Value::as_bool) == Some(true) {
                Ok(serde_json::json!({ "delivered": true }))
            } else {
                Err("invalid-response")
            };
        }
        let status: Status = serde_json::from_slice(&self.body).map_err(|_| "invalid-response")?;
        if status.protocol_version != 1 {
            return Err("unsupported-version");
        }
        Ok(serde_json::json!({ "status": status }))
    }
}

fn chat_ui(caller: &runtime_context::Principal) -> bool {
    caller.component_id == "ui"
        && runtime_context::selected_providers("rintawa.chat", 1)
            .is_ok_and(|chat| chat.len() == 1 && chat[0].instance_id == caller.instance_id)
}

fn http_error(error: http_request::Error) -> &'static str {
    match error {
        http_request::Error::PermissionDenied | http_request::Error::ForbiddenDestination => {
            "permission-required"
        }
        http_request::Error::ResponseTooLarge => "invalid-response",
        _ => "unreachable",
    }
}

#[test]
fn idle_webview_keeps_only_the_same_session_and_cannot_consume_messages() {
    let mut l = SessionLease::new("owner".into(),"Player".into(),8765,100);
    assert!(l.heartbeat(6099).is_none());
    for n in 1..=12 {
        let now=100+6000*n;
        let v: serde_json::Value=serde_json::from_slice(&l.heartbeat(now).unwrap()).unwrap();
        assert_eq!(v,serde_json::json!({"player":"Player","sessionId":"owner"}));
        assert!(l.heartbeat(now+1).is_none());
    }
    assert!(l.heartbeat(80_000).is_none());
    assert!(l.heartbeat(u64::MAX).is_none());
}

fn reply(query: u64, result: Result<serde_json::Value, &'static str>) {
    let value = match result {
        Ok(value) => value,
        Err(error) => serde_json::json!({ "error": error }),
    };
    let _ = transport::reply_query(query, Some(value.to_string().as_bytes()));
}

#[cfg(test)]
#[test]
fn inbox_preserves_history_capability_and_cursor_across_the_bridge() {
    for payload in [
        serde_json::json!({"messages":[]}),
        serde_json::json!({"messages":[],"supportsHistory":true}),
        serde_json::json!({"messages":[],"supportsHistory":true,"historyBefore":"cursor"}),
    ] {
        let inbox: Inbox = serde_json::from_value(payload.clone()).unwrap();
        assert_eq!(serde_json::to_value(inbox).unwrap(), payload);
    }
}

#[cfg(all(test, feature = "dev"))]
#[test]
fn inbox_preserves_hug_results_and_plain_petting() {
    for result in ["completed", "cancelled", "declined"] {
        let payload = serde_json::json!({"messages":[], "gesture":{
            "id":"event", "botId":"bot", "conversationId":"chat", "kind":"contact",
            "zone":"pair", "type":"hug", "result":result
        }});
        let inbox: Inbox = serde_json::from_value(payload.clone()).unwrap();
        assert_eq!(serde_json::to_value(inbox).unwrap(), payload);
    }
    let payload = serde_json::json!({"messages":[], "gesture":{
        "id":"event", "botId":"bot", "conversationId":"chat", "kind":"petted"
    }});
    let inbox: Inbox = serde_json::from_value(payload.clone()).unwrap();
    assert_eq!(serde_json::to_value(inbox).unwrap(), payload);
}

export!(Bridge);
