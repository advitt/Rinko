package dev.byakushiki.avatar.client.model;

import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.util.math.MathHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fast AST-compiled Bedrock/YSM Molang evaluator with per-entity variable state.
 */
public final class MolangEvaluator {

    private MolangEvaluator() {}

    public interface Expr {
        double eval(Context ctx);
    }

    public static final class Context {
        public final Map<String, Double> vars = new HashMap<>();
        public double animTime;
        public double lifeTime;
        public double timeStamp;
        public double groundSpeed;
        public double verticalSpeed;
        public double yawSpeed;
        public double headYaw;
        public double headPitch;
        public boolean isSneaking;
        public boolean hasMainhand;
        public boolean hasOffhand;
        public int foodLevel = 20;

        public void updateFromEntity(AbstractClientPlayerEntity entity, float tickDelta, double animTimeSec, double prevYawSpeed) {
            double dx = entity.getX() - entity.prevX;
            double dy = entity.getY() - entity.prevY;
            double dz = entity.getZ() - entity.prevZ;
            this.groundSpeed = Math.sqrt(dx * dx + dz * dz) * 20.0;
            this.verticalSpeed = dy * 20.0;
            this.yawSpeed = prevYawSpeed;
            this.lifeTime = (entity.age + tickDelta) / 20.0;
            this.timeStamp = this.lifeTime;
            this.animTime = animTimeSec;
            float bodyYaw = MathHelper.lerpAngleDegrees(tickDelta, entity.prevBodyYaw, entity.bodyYaw);
            float headYawAbs = MathHelper.lerpAngleDegrees(tickDelta, entity.prevHeadYaw, entity.headYaw);
            this.headYaw = MathHelper.wrapDegrees(headYawAbs - bodyYaw);
            this.headPitch = MathHelper.lerp(tickDelta, entity.prevPitch, entity.getPitch());
            this.isSneaking = entity.isInSneakingPose() || entity.isSneaking();
            this.hasMainhand = !entity.getMainHandStack().isEmpty();
            this.hasOffhand = !entity.getOffHandStack().isEmpty();
            this.foodLevel = entity.getHungerManager().getFoodLevel();
        }
    }

    public static Expr compileConstant(double value) {
        return ctx -> value;
    }

    public static Expr compile(String raw) {
        if (raw == null) return ctx -> 0.0;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length()>8192) return ctx -> 0.0;
        try {
            return compileConstant(Double.parseDouble(trimmed));
        } catch (NumberFormatException ignored) {}

        try {
            return new Parser(trimmed).parseProgram();
        } catch (RuntimeException | StackOverflowError ignored) {
            return ctx -> 0.0;
        }
    }

    private static final class Parser {
        private final String s;
        private int pos = 0;

        Parser(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        boolean peek(String tok) {
            skipWs();
            return s.startsWith(tok, pos);
        }

        boolean match(String tok) {
            if (peek(tok)) {
                pos += tok.length();
                return true;
            }
            return false;
        }

        Expr parseProgram() {
            List<Expr> stmts = new ArrayList<>();
            while (true) {
                skipWs();
                if (pos >= s.length()) break;
                if (match(";")) continue;
                stmts.add(parseStatement());
                match(";");
            }
            if (stmts.isEmpty()) return ctx -> 0.0;
            if (stmts.size() == 1) return stmts.get(0);
            return ctx -> {
                double res = 0.0;
                for (Expr st : stmts) {
                    res = st.eval(ctx);
                }
                return res;
            };
        }

        Expr parseStatement() {
            skipWs();
            if (s.startsWith("return ", pos)) {
                pos += 7;
                return parseTernary();
            }
            int save = pos;
            String ident = tryReadIdentifier();
            if (ident != null && !peek("==") && !peek("!=") && match("=")) {
                Expr rhs = parseTernary();
                String normVar = normalizeVarName(ident);
                return ctx -> {
                    double v = rhs.eval(ctx);
                    ctx.vars.put(normVar, v);
                    return v;
                };
            }
            pos = save;
            return parseTernary();
        }

        String tryReadIdentifier() {
            skipWs();
            int start = pos;
            if (pos >= s.length()) return null;
            char c = s.charAt(pos);
            if (!Character.isLetter(c) && c != '_') return null;
            while (pos < s.length()) {
                char ch = s.charAt(pos);
                if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '.') {
                    pos++;
                } else {
                    break;
                }
            }
            return s.substring(start, pos);
        }

        Expr parseTernary() {
            Expr cond = parseNullCoalesce();
            if (match("?")) {
                Expr t = parseTernary();
                Expr f = match(":") ? parseTernary() : (ctx -> 0.0);
                return ctx -> (cond.eval(ctx) != 0.0) ? t.eval(ctx) : f.eval(ctx);
            }
            return cond;
        }

        Expr parseNullCoalesce() {
            skipWs();
            int save = pos;
            String ident = tryReadIdentifier();
            if (ident != null && match("??")) {
                Expr fallback = parseNullCoalesce();
                String key = normalizeVarName(ident);
                return ctx -> {
                    Double val = ctx.vars.get(key);
                    return val != null ? val : fallback.eval(ctx);
                };
            }
            pos = save;
            return parseOr();
        }

        Expr parseOr() {
            Expr left = parseAnd();
            while (match("||")) {
                Expr right = parseAnd();
                Expr l = left;
                left = ctx -> (l.eval(ctx) != 0.0 || right.eval(ctx) != 0.0) ? 1.0 : 0.0;
            }
            return left;
        }

        Expr parseAnd() {
            Expr left = parseEquality();
            while (match("&&")) {
                Expr right = parseEquality();
                Expr l = left;
                left = ctx -> (l.eval(ctx) != 0.0 && right.eval(ctx) != 0.0) ? 1.0 : 0.0;
            }
            return left;
        }

        Expr parseEquality() {
            Expr left = parseComparison();
            while (true) {
                if (match("==")) {
                    Expr right = parseComparison();
                    Expr l = left;
                    left = ctx -> (Math.abs(l.eval(ctx) - right.eval(ctx)) < 1.0e-6) ? 1.0 : 0.0;
                } else if (match("!=")) {
                    Expr right = parseComparison();
                    Expr l = left;
                    left = ctx -> (Math.abs(l.eval(ctx) - right.eval(ctx)) >= 1.0e-6) ? 1.0 : 0.0;
                } else {
                    break;
                }
            }
            return left;
        }

        Expr parseComparison() {
            Expr left = parseAddSub();
            while (true) {
                if (match("<=")) {
                    Expr right = parseAddSub();
                    Expr l = left;
                    left = ctx -> (l.eval(ctx) <= right.eval(ctx)) ? 1.0 : 0.0;
                } else if (match(">=")) {
                    Expr right = parseAddSub();
                    Expr l = left;
                    left = ctx -> (l.eval(ctx) >= right.eval(ctx)) ? 1.0 : 0.0;
                } else if (match("<")) {
                    Expr right = parseAddSub();
                    Expr l = left;
                    left = ctx -> (l.eval(ctx) < right.eval(ctx)) ? 1.0 : 0.0;
                } else if (match(">")) {
                    Expr right = parseAddSub();
                    Expr l = left;
                    left = ctx -> (l.eval(ctx) > right.eval(ctx)) ? 1.0 : 0.0;
                } else {
                    break;
                }
            }
            return left;
        }

        Expr parseAddSub() {
            Expr left = parseMulDiv();
            while (true) {
                if (match("+")) {
                    Expr right = parseMulDiv();
                    Expr l = left;
                    left = ctx -> l.eval(ctx) + right.eval(ctx);
                } else if (match("-")) {
                    Expr right = parseMulDiv();
                    Expr l = left;
                    left = ctx -> l.eval(ctx) - right.eval(ctx);
                } else {
                    break;
                }
            }
            return left;
        }

        Expr parseMulDiv() {
            Expr left = parseUnary();
            while (true) {
                if (match("*")) {
                    Expr right = parseUnary();
                    Expr l = left;
                    left = ctx -> l.eval(ctx) * right.eval(ctx);
                } else if (match("/")) {
                    Expr right = parseUnary();
                    Expr l = left;
                    left = ctx -> {
                        double denom = right.eval(ctx);
                        return Math.abs(denom) < 1.0e-9 ? 0.0 : l.eval(ctx) / denom;
                    };
                } else {
                    break;
                }
            }
            return left;
        }

        Expr parseUnary() {
            if (match("!")) {
                Expr inner = parseUnary();
                return ctx -> inner.eval(ctx) == 0.0 ? 1.0 : 0.0;
            }
            if (match("-")) {
                Expr inner = parseUnary();
                return ctx -> -inner.eval(ctx);
            }
            if (match("+")) {
                return parseUnary();
            }
            return parsePrimary();
        }

        Expr parsePrimary() {
            skipWs();
            if (match("(")) {
                Expr inner = parseTernary();
                match(")");
                return inner;
            }
            if (pos < s.length() && (s.charAt(pos) == '\'' || s.charAt(pos) == '"')) {
                char q = s.charAt(pos++);
                while (pos < s.length() && s.charAt(pos) != q) pos++;
                if (pos < s.length()) pos++;
                return ctx -> 0.0;
            }
            if (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) {
                int start = pos;
                while (pos < s.length()) {
                    char c = s.charAt(pos);
                    if (Character.isDigit(c) || c == '.') pos++;
                    else break;
                }
                double val = Double.parseDouble(s.substring(start, pos));
                return ctx -> val;
            }
            String ident = tryReadIdentifier();
            if (ident == null) {
                if (pos < s.length()) pos++;
                return ctx -> 0.0;
            }
            String lower = ident.toLowerCase(Locale.ROOT);
            if (match("(")) {
                List<Expr> args = new ArrayList<>();
                if (!peek(")")) {
                    while (true) {
                        args.add(parseTernary());
                        if (!match(",")) break;
                    }
                }
                match(")");
                return compileFunction(lower, args);
            }
            return compileSymbol(lower, ident);
        }

        private Expr compileFunction(String name, List<Expr> args) {
            return switch (name) {
                case "math.sin" -> ctx -> args.isEmpty() ? 0.0 : Math.sin(Math.toRadians(args.get(0).eval(ctx)));
                case "math.cos" -> ctx -> args.isEmpty() ? 0.0 : Math.cos(Math.toRadians(args.get(0).eval(ctx)));
                case "math.abs" -> ctx -> args.isEmpty() ? 0.0 : Math.abs(args.get(0).eval(ctx));
                case "math.exp" -> ctx -> args.isEmpty() ? 0.0 : Math.exp(args.get(0).eval(ctx));
                case "math.sqrt" -> ctx -> args.isEmpty() ? 0.0 : Math.sqrt(Math.max(0.0, args.get(0).eval(ctx)));
                case "math.floor" -> ctx -> args.isEmpty() ? 0.0 : Math.floor(args.get(0).eval(ctx));
                case "math.ceil" -> ctx -> args.isEmpty() ? 0.0 : Math.ceil(args.get(0).eval(ctx));
                case "math.round" -> ctx -> args.isEmpty() ? 0.0 : Math.round(args.get(0).eval(ctx));
                case "math.pow" -> ctx -> args.size() < 2 ? 0.0 : Math.pow(args.get(0).eval(ctx), args.get(1).eval(ctx));
                case "math.min" -> ctx -> args.size() < 2 ? 0.0 : Math.min(args.get(0).eval(ctx), args.get(1).eval(ctx));
                case "math.max" -> ctx -> args.size() < 2 ? 0.0 : Math.max(args.get(0).eval(ctx), args.get(1).eval(ctx));
                case "math.clamp" -> ctx -> args.size() < 3 ? 0.0 : Math.max(args.get(1).eval(ctx), Math.min(args.get(2).eval(ctx), args.get(0).eval(ctx)));
                case "math.lerp" -> ctx -> {
                    if (args.size() < 3) return 0.0;
                    double a = args.get(0).eval(ctx);
                    double b = args.get(1).eval(ctx);
                    double t = args.get(2).eval(ctx);
                    return a + (b - a) * t;
                };
                case "math.mod" -> ctx -> {
                    if (args.size() < 2) return 0.0;
                    double b = args.get(1).eval(ctx);
                    return Math.abs(b) < 1.0e-9 ? 0.0 : args.get(0).eval(ctx) % b;
                };
                case "math.random" -> ctx -> {
                    if (args.size() >= 2) {
                        double min = args.get(0).eval(ctx);
                        double max = args.get(1).eval(ctx);
                        return min + ThreadLocalRandom.current().nextDouble() * Math.max(0.0, max - min);
                    }
                    return ThreadLocalRandom.current().nextDouble();
                };
                case "ysm.particle" -> ctx -> 0.0;
                default -> ctx -> 0.0;
            };
        }

        private Expr compileSymbol(String lower, String rawIdent) {
            return switch (lower) {
                case "math.pi" -> ctx -> Math.PI;
                case "true" -> ctx -> 1.0;
                case "false" -> ctx -> 0.0;
                case "q.anim_time", "query.anim_time" -> ctx -> ctx.animTime;
                case "q.life_time", "query.life_time" -> ctx -> ctx.lifeTime;
                case "q.time_stamp", "query.time_stamp" -> ctx -> ctx.timeStamp;
                case "q.ground_speed", "query.ground_speed" -> ctx -> ctx.groundSpeed;
                case "q.vertical_speed", "query.vertical_speed" -> ctx -> ctx.verticalSpeed;
                case "q.yaw_speed", "query.yaw_speed" -> ctx -> ctx.yawSpeed;
                case "q.is_sneaking", "query.is_sneaking" -> ctx -> ctx.isSneaking ? 1.0 : 0.0;
                case "q.position_delta", "query.position_delta" -> ctx -> ctx.groundSpeed / 20.0;
                case "ysm.head_yaw", "q.head_y_rotation", "query.head_y_rotation" -> ctx -> ctx.headYaw;
                case "ysm.head_pitch", "q.head_x_rotation", "query.head_x_rotation" -> ctx -> ctx.headPitch;
                case "ysm.has_mainhand" -> ctx -> ctx.hasMainhand ? 1.0 : 0.0;
                case "ysm.has_offhand" -> ctx -> ctx.hasOffhand ? 1.0 : 0.0;
                case "ysm.food_level" -> ctx -> ctx.foodLevel;
                default -> {
                    String varKey = normalizeVarName(rawIdent);
                    yield ctx -> ctx.vars.getOrDefault(varKey, 0.0);
                }
            };
        }

        private static String normalizeVarName(String ident) {
            String low = ident.toLowerCase(Locale.ROOT);
            if (low.startsWith("variable.")) {
                return "v." + ident.substring("variable.".length());
            }
            return ident;
        }
    }
}
