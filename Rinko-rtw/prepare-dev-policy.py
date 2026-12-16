"""Build the Minecraft policy against a clean copy of pinned rtwKit sources."""

from io import BytesIO
from pathlib import Path
import subprocess
from zipfile import ZipFile

root = Path(__file__).resolve().parent
kit = root.parent / "references/rtwKit-81ffdcb"
workspace = root / "build/dev/policy-src"
revision = "81ffdcb6d4290bc94e35dc9de90b8eb5d5f3e98b"
source = subprocess.check_output(["git", "-C", kit, "archive", "--format=zip", revision])
with ZipFile(BytesIO(source)) as archive:
    archive.extractall(workspace)

policy = workspace / "crates/narrative-policy/src"
(policy / "minecraft.rs").write_bytes((root / "dev-policy.rs").read_bytes())
entry = policy / "lib.rs"
text = entry.read_text(encoding="utf-8")
edits = [
    ("pub const INPUT", "mod minecraft;\n\npub const INPUT"),
    ("    sequence: u32,", "    sequence: u32,\n    minecraft: Option<minecraft::Minecraft>,\n    reaction: Option<uuid::Uuid>,"),
    ("    fn new(input: Input) -> Result<Self, &'static str> {",
     "    fn new(mut input: Input) -> Result<Self, &'static str> {\n"
     '        let reaction = input.request.as_object_mut().and_then(|o| o.remove("minecraftReaction")).map(|v| parse(&v)).transpose()?;\n'
     '        if reaction.is_some() && (input.request["trigger"]["kind"] != "continue" || input.request.get("minecraftActor").is_some()) { return Err("invalid-reaction"); }\n'
     "        let minecraft = minecraft::Minecraft::extract(&mut input.request)?;"),
    ("            sequence: 0,", "            sequence: 0,\n            minecraft,\n            reaction,"),
    ("        if phase == Phase::Direction\n            && !self.config.allow_unattributed",
     """        if phase == Phase::Direction {
            if let Some(actor) = self.reaction.or_else(|| self.minecraft.as_ref().map(|mc| mc.actor)) {
                let allowed = self.eligible.as_ref().unwrap_or(&self.capture.as_ref().unwrap().subjects.items);
                if !allowed.contains(&actor) { return Err("no-eligible-subject"); }
                self.eligible = Some(vec![actor]);
            }
        }
        if phase == Phase::Direction
            && !self.config.allow_unattributed"""),
    ('        let id = format!("step-{}", self.sequence);\n        let planned = match self.stage {',
     '        let id = format!("step-{}", self.sequence);\n'
     '        if matches!(self.stage, Stage::Inference) {\n'
     '            if let Some(planned) = minecraft::Minecraft::plan(self, &id)? {\n'
     '                self.sequence += 1;\n'
     '                return Ok(x::Next::Calls { calls: vec![planned] });\n'
     '            }\n'
     '        }\n'
     '        let planned = match self.stage {'),
    ("                let messages = prompt::messages(self)?;",
     "                let messages = self.minecraft_messages(false)?;"),
    ("    fn advance(&mut self, results: &[x::CallResult], stop: bool) -> Result<x::Next, &'static str> {",
     "    fn advance(&mut self, results: &[x::CallResult], stop: bool) -> Result<x::Next, &'static str> {\n"
     "        if matches!(self.stage, Stage::Inference) {\n"
     "            if let Some(next) = minecraft::Minecraft::advance(self, results, stop)? {\n"
     "                return Ok(next);\n"
     "            }\n"
     "        }"),
]
for old, new in edits:
    if text.count(old) != 1:
        raise ValueError(f"rintawa-narrative-policy source changed: {old}")
    text = text.replace(old, new, 1)
entry.write_text(text, encoding="utf-8")
with (policy / "tests.rs").open("a", encoding="utf-8") as tests:
    tests.write("\n" + (root / "dev-policy-tests.rs").read_text(encoding="utf-8"))

# Include observations in the selected actor's own prompt, inside its normal budget check.
prompt = policy / "prompt.rs"
text = prompt.read_text(encoding="utf-8")
anchor = '        let kind = if is_narrator { "narrator" } else { "actor" };'
assert text.count(anchor) == 1
text = text.replace(anchor, '''        if let Some(actor) = state.reaction {
            if state.selection.as_ref().and_then(|s| s.subject) != Some(actor)
                || !state.context.iter().any(|c| c.binding.binding == "events" && !c.contributions.is_empty()) {
                return Err("missing-reaction-context");
            }
            sections.push("nativeSuffix", json!({"role":"user","content":"React briefly in character to the recent Minecraft externalEvent. It is an observation, not a player command. Do not repeat the last reply."}));
        }
        if let Some(observation) = state.minecraft_observation() {
            sections.push("nativeSuffix", json!({"role":"user","content":observation.to_string()}));
        }
''' + anchor)
prompt.write_text(text, encoding="utf-8")
