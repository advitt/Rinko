#[test]
fn minecraft_bridge_uses_recent_context_and_reports_partial_failure_once() {
    let mut request = initial(config());
    let actor = Uuid::from_u128(2);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":Uuid::from_u128(4)}});
    let mut reply = step(request.clone()).unwrap();
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    let mut source=captured();
    source["history"]["items"]=json!([
        {"role":"user","text":"мост через обрыв из земли","label":null,"subject":null},
        {"role":"assistant","text":"Начать?","label":"Rin","subject":actor},
        {"role":"user","text":"ну иди тогда строй","label":null,"subject":null}]);
    next!("capture",SOURCE,source);
    next!("choose",DIRECTION,json!({"finish":false,"continueAfterReply":false,"subject":actor,
        "attribution":{"label":"Rin"},"instruction":"Respond"}));
    let schema="dev.rinko.minecraft.result@1";
    next!("inspect",schema,json!({"bindingId":"bound","tools":[{"name":"perform_steps"}],
        "state":{"bridgeAhead":{"distance":36,"blocksRequired":49,"hotbarBlocks":55,"missing":0}}}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    let data: Value=serde_json::from_str(calls[0].input["messages"][1]["content"].as_str().unwrap()).unwrap();
    // The AI provider's active preset controls the whole generation, including reasoning.
    assert_eq!(calls[0].input.get("maxOutputTokens"),Some(&Value::Null));
    assert_eq!(data["request"],"ну иди тогда строй");
    assert_eq!(data["recent"][0]["text"],"мост через обрыв из земли");
    assert_eq!(data["minecraft"]["state"]["bridgeAhead"]["distance"],36);
    let instructions=calls[0].input["messages"][0]["content"].as_str().unwrap();
    assert!(instructions.contains("bridge look 64") && instructions.contains("bridgeAhead"));
    let args=json!({"steps":"equip dirt; bridge look 64"});
    next!("generate",INFERENCE,json!({"text":json!({"tool":"perform_steps","arguments":args.to_string()}).to_string()}));
    next!("revalidate",SOURCE,json!({"valid":true}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert_eq!(calls[0].input["arguments"],args);
    next!("apply",schema,json!({"result":{"state":"running"}}));
    next!("status",schema,json!({"result":{"state":"failed","reason":"bridge-incomplete","progress":{"placed":3}}}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    let prompt=calls[0].input["messages"].to_string();
    assert!(prompt.contains("minecraftResults") && prompt.contains("bridge-incomplete") && prompt.contains("placed"));
}

#[test]
fn minecraft_bring_revalidates_after_stopping_follow() {
    let mut request = initial(config());
    let actor = Uuid::from_u128(2);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":Uuid::from_u128(4)}});
    let mut reply = step(request.clone()).unwrap();
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    next!("capture", SOURCE, captured());
    next!("choose", DIRECTION, json!({"finish":false,"continueAfterReply":false,
        "subject":actor,"attribution":{"label":"ChatGPT"},"instruction":"Respond"}));
    let schema = "dev.rinko.minecraft.result@1";
    next!("inspect", schema, json!({"bindingId":"bound","state":{"task":"active=true | task=<Following player Player> Near Player"},
        "tools":[{"name":"stop_following"},{"name":"bring_item"}]}));
    let args = json!({"item":"minecraft:oak_log","count":2});
    next!("generate", INFERENCE, json!({"text":json!({"tool":"bring_item","arguments":args.to_string()}).to_string()}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["name"], "stop_following");
    let first = calls[0].input["operationId"].clone();
    next!("apply", schema, json!({"result":{"state":"cancelled","continuous":true}}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["name"], "bring_item");
    assert_eq!(calls[0].input["arguments"], args);
    assert_ne!(calls[0].input["operationId"], first);
    next!("apply", schema, json!({"result":{"state":"running"}}));
    next!("status", schema, json!({"result":{"state":"completed","dropped":2}}));
    assert_eq!(operation(&reply), "generate");
}

#[test]
fn minecraft_follow_survives_capture_and_uses_the_bound_actor() {
    let mut cfg = config();
    cfg.character_expressions = true;
    let mut request = initial(cfg);
    let actor = Uuid::from_u128(2);
    let conversation = Uuid::from_u128(3);
    let message = Uuid::from_u128(4);
    request.input["request"] = json!({"conversationId":conversation,"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":message}});
    let mut reply = step(request.clone()).unwrap();
    let x::Next::Check { call } = &reply.next else { panic!() };
    assert_eq!(call.operation,"publish-expression");
    let checked = x::CallResult {
        id:call.id.clone(),status:x::Status::Completed,output_schema:OUTPUT.into(),
        value:Value::Null,error:None,receipt:Value::Null,
    };
    reply=advance(&mut request,reply,vec![checked]);
    let mut source = captured();
    source["history"]["items"][0]["text"] = json!("иди за мной");
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    source["subjects"]["items"] = json!([Uuid::from_u128(5), actor]);
    next!("capture", SOURCE, source);
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["subjects"], json!([actor]));
    next!("choose", DIRECTION, json!({"finish":false,"continueAfterReply":false,
        "subject":actor,"attribution":{"label":"ChatGPT"},"instruction":"Respond"}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["conversationId"], json!(conversation));
    let schema = "dev.rinko.minecraft.result@1";
    next!("inspect", schema, json!({"bindingId":"bound","tools":[{"name":"follow_player"}],"state":{"perception":{"event":"gift"}}}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert!(calls[0].input["messages"].to_string().contains("иди за мной"));
    next!("generate", INFERENCE, json!({"text":json!({"tool":"follow_player","arguments":"{}"}).to_string()}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["conversationId"], json!(conversation));
    assert_eq!(calls[0].input["actorId"], json!(actor));
    assert_eq!(calls[0].input["name"], "follow_player");
    assert_eq!(calls[0].input["operationId"], json!(Uuid::from_u128(message.as_u128() ^ 0x6c95)));
    next!("apply", schema, json!({"result":{"state":"running","continuous":true}}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    let messages=calls[0].input["messages"].to_string();
    assert!(messages.contains("minecraftResults") && messages.contains("gift") && messages.contains("currentResponse"));
    let cue=json!({"emotion":"joy","intensity":0.85,"attention":{"target":"speaker"}});
    next!("generate", INFERENCE, json!({"text":json!({"text":"Иду за тобой.","expression":cue}).to_string()}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    assert_eq!(operation(&reply), "publish-expression");
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["expression"],cue);
}

#[test]
fn petting_continue_projects_only_the_recipient_and_cannot_plan_tools() {
    let actor = Uuid::from_u128(2);
    let mut cfg = config();
    cfg.context.push(ContextBinding {
        binding: "events".into(), required: true, phase: Phase::Output,
        projection: Projection { capture:false, subjects:true, context_refs:false, related_refs:false, history:false },
        budget_bytes:8192, min_eligible_subjects:None,
    });
    let mut request = initial(cfg);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftReaction":actor,
        "trigger":{"kind":"continue","expectedHead":null,"expectedRevision":"0"}});
    let mut reply=step(request.clone()).unwrap();
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    let mut source=captured();
    source["subjects"]["items"]=json!([actor,Uuid::from_u128(5)]);
    next!("capture",SOURCE,source);
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert_eq!(calls[0].input["subjects"],json!([actor]));
    next!("choose",DIRECTION,json!({"finish":false,"continueAfterReply":false,"subject":actor,
        "attribution":{"label":"Rin"},"instruction":"Respond"}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert_eq!(calls[0].binding,"events");
    next!("collect",CONTEXT,json!({"contributions":[{"id":"event-00","schema":"rintawa.context.facts@1",
        "value":{"text":"minecraft.petted","sourceRefs":[actor]},"provenance":{"digest":"x"},"revision":"1"}],
        "complete":true,"omittedReason":null}));
    next!("revalidate",SOURCE,json!({"valid":true}));
    next!("revalidate",CONTEXT,json!({"valid":true}));
    assert_eq!(operation(&reply),"generate");
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert!(calls[0].input["messages"].to_string().contains("minecraft.petted"));
    next!("generate",INFERENCE,json!({"text":"Мур!"}));
    next!("revalidate",SOURCE,json!({"valid":true}));
    next!("revalidate",CONTEXT,json!({"valid":true}));
    assert_eq!(operation(&reply),"finalize");
}
