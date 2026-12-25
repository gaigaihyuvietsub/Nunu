package com.lp.nunu.runtime;

import com.lp.nunu.host.MimiBridge;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java host evaluator strictly for the Nunu 0.4 / 4.2.1 source subset used by
 * the unmodified runtime files (Mimi.nni, Lulu.nni, Kitykity.nni) and examples_hello.nni.
 *
 * This does NOT redefine official Nunu syntax and is NOT a native ARM port of the
 * Linux x86_64 CLI. It allows Android devices and JVM tests to boot Mimi/Lulu/Kitykity
 * and route Mimi_host_call envelopes through a NunuHost via MimiBridge.
 */
public final class NunuSubsetRunner {
    public interface SourceLoader {
        String load(String path) throws IOException;
    }

    public interface OutputSink {
        void println(String line);
    }

    public static final class EvalException extends RuntimeException {
        public EvalException(String message) { super(message); }
    }

    private enum TokType {
        IDENT, NUMBER, STRING,
        LPAREN, RPAREN, LBRACE, RBRACE, LBRACKET, RBRACKET, COMMA,
        PLUS, MINUS, STAR, SLASH,
        EQ, EQEQ, NEQ, LT, LTE, GT, GTE, ANDAND, OROR, BANG,
        EOF
    }

    private static final class Token {
        final TokType type;
        final String text;
        final int line;

        Token(TokType type, String text, int line) {
            this.type = type;
            this.text = text;
            this.line = line;
        }
    }

    private static final class FnDef {
        final String name;
        final List<String> params;
        final List<Stmt> body;

        FnDef(String name, List<String> params, List<Stmt> body) {
            this.name = name;
            this.params = params;
            this.body = body;
        }
    }

    private static final class ReturnSignal extends RuntimeException {
        final Object value;

        ReturnSignal(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    private interface Stmt { }
    private static final class ImportStmt implements Stmt { final String path; ImportStmt(String p) { path = p; } }
    private static final class FnStmt implements Stmt { final FnDef fn; FnStmt(FnDef f) { fn = f; } }
    private static final class AssignStmt implements Stmt { final String name; final Expr expr; AssignStmt(String n, Expr e) { name = n; expr = e; } }
    private static final class PrintStmt implements Stmt { final Expr expr; PrintStmt(Expr e) { expr = e; } }
    private static final class ReturnStmt implements Stmt { final Expr expr; ReturnStmt(Expr e) { expr = e; } }
    private static final class IfStmt implements Stmt { final Expr cond; final List<Stmt> thenB; final List<Stmt> elseB; IfStmt(Expr c, List<Stmt> t, List<Stmt> e) { cond = c; thenB = t; elseB = e; } }
    private static final class WhileStmt implements Stmt { final Expr cond; final List<Stmt> body; WhileStmt(Expr c, List<Stmt> b) { cond = c; body = b; } }
    private static final class ExprStmt implements Stmt { final Expr expr; ExprStmt(Expr e) { expr = e; } }

    private interface Expr { }
    private static final class LitExpr implements Expr { final Object value; LitExpr(Object v) { value = v; } }
    private static final class VarExpr implements Expr { final String name; VarExpr(String n) { name = n; } }
    private static final class ListExpr implements Expr { final List<Expr> items; ListExpr(List<Expr> i) { items = i; } }
    private static final class UnaryExpr implements Expr { final TokType op; final Expr right; UnaryExpr(TokType o, Expr r) { op = o; right = r; } }
    private static final class BinaryExpr implements Expr { final TokType op; final Expr left; final Expr right; BinaryExpr(TokType o, Expr l, Expr r) { op = o; left = l; right = r; } }
    private static final class CallExpr implements Expr { final String name; final List<Expr> args; CallExpr(String n, List<Expr> a) { name = n; args = a; } }
    private static final class IndexExpr implements Expr { final Expr target; final Expr index; IndexExpr(Expr t, Expr i) { target = t; index = i; } }

    private final SourceLoader sourceLoader;
    private final OutputSink outputSink;
    private MimiBridge bridge;
    private final Map<String, Object> globals = new LinkedHashMap<>();
    private final Map<String, FnDef> functions = new LinkedHashMap<>();
    private final Deque<Map<String, Object>> paramFrames = new ArrayDeque<>();
    private final Set<String> imported = new HashSet<>();
    private final List<String> bundleRequests = new ArrayList<>();
    private int maxSteps = 200_000;
    private int steps = 0;

    public NunuSubsetRunner(SourceLoader sourceLoader, OutputSink outputSink, MimiBridge bridge) {
        this.sourceLoader = sourceLoader;
        this.outputSink = outputSink != null ? outputSink : line -> { };
        this.bridge = bridge;
    }

    public void setBridge(MimiBridge bridge) {
        this.bridge = bridge;
    }

    public void setMaxSteps(int maxSteps) {
        this.maxSteps = Math.max(1000, maxSteps);
    }

    public List<String> getBundleRequests() {
        return new ArrayList<>(bundleRequests);
    }

    public Object getGlobal(String name) {
        return globals.get(name);
    }

    public boolean hasFunction(String name) {
        return functions.containsKey(name);
    }

    public int getFunctionCount() {
        return functions.size();
    }

    public void loadFile(String path) throws IOException {
        if (sourceLoader == null) throw new IOException("No SourceLoader configured for import: " + path);
        if (imported.contains(path)) return;
        imported.add(path);
        String source = sourceLoader.load(path);
        execute(source);
    }

    public void execute(String source) {
        steps = 0;
        List<Token> tokens = tokenize(source == null ? "" : source);
        List<Stmt> program = new Parser(tokens).parseProgram();
        execBlock(program);
    }

    public Object call(String name, Object... args) {
        steps = 0;
        List<Object> argList = new ArrayList<>();
        if (args != null) {
            for (Object a : args) argList.add(a);
        }
        return invokeFunction(name, argList);
    }

    private void tick() {
        if (++steps > maxSteps) {
            throw new EvalException("Step limit exceeded (" + maxSteps + ")");
        }
    }

    private void execBlock(List<Stmt> stmts) {
        for (Stmt s : stmts) {
            execStmt(s);
        }
    }

    private void execStmt(Stmt s) {
        tick();
        if (s instanceof ImportStmt) {
            String path = ((ImportStmt) s).path;
            try {
                loadFile(path);
            } catch (IOException e) {
                throw new EvalException("Failed to import " + path + ": " + e.getMessage());
            }
        } else if (s instanceof FnStmt) {
            FnDef fn = ((FnStmt) s).fn;
            functions.put(fn.name, fn);
        } else if (s instanceof AssignStmt) {
            AssignStmt a = (AssignStmt) s;
            Object val = evalExpr(a.expr);
            setVar(a.name, val);
        } else if (s instanceof PrintStmt) {
            Object val = evalExpr(((PrintStmt) s).expr);
            outputSink.println(stringify(val));
        } else if (s instanceof ReturnStmt) {
            Expr e = ((ReturnStmt) s).expr;
            Object val = e == null ? null : evalExpr(e);
            throw new ReturnSignal(val);
        } else if (s instanceof IfStmt) {
            IfStmt i = (IfStmt) s;
            if (isTruthy(evalExpr(i.cond))) {
                execBlock(i.thenB);
            } else if (i.elseB != null) {
                execBlock(i.elseB);
            }
        } else if (s instanceof WhileStmt) {
            WhileStmt w = (WhileStmt) s;
            while (isTruthy(evalExpr(w.cond))) {
                tick();
                execBlock(w.body);
            }
        } else if (s instanceof ExprStmt) {
            evalExpr(((ExprStmt) s).expr);
        }
    }

    private Object evalExpr(Expr e) {
        tick();
        if (e instanceof LitExpr) return ((LitExpr) e).value;
        if (e instanceof VarExpr) return getVar(((VarExpr) e).name);
        if (e instanceof ListExpr) {
            List<Object> out = new ArrayList<>();
            for (Expr item : ((ListExpr) e).items) out.add(evalExpr(item));
            return out;
        }
        if (e instanceof UnaryExpr) {
            UnaryExpr u = (UnaryExpr) e;
            Object r = evalExpr(u.right);
            if (u.op == TokType.MINUS) return -toLong(r);
            if (u.op == TokType.BANG) return !isTruthy(r);
            throw new EvalException("Unsupported unary operator: " + u.op);
        }
        if (e instanceof BinaryExpr) {
            BinaryExpr b = (BinaryExpr) e;
            if (b.op == TokType.ANDAND) {
                return isTruthy(evalExpr(b.left)) && isTruthy(evalExpr(b.right));
            }
            if (b.op == TokType.OROR) {
                return isTruthy(evalExpr(b.left)) || isTruthy(evalExpr(b.right));
            }
            Object l = evalExpr(b.left);
            Object r = evalExpr(b.right);
            switch (b.op) {
                case PLUS:
                    if (l instanceof List && r instanceof List) {
                        List<Object> merged = new ArrayList<>((List<?>) l);
                        merged.addAll((List<?>) r);
                        return merged;
                    }
                    if (l instanceof String || r instanceof String) {
                        return stringify(l) + stringify(r);
                    }
                    return toLong(l) + toLong(r);
                case MINUS: return toLong(l) - toLong(r);
                case STAR: return toLong(l) * toLong(r);
                case SLASH: {
                    long denom = toLong(r);
                    if (denom == 0) throw new EvalException("Division by zero");
                    return toLong(l) / denom;
                }
                case EQEQ: return equalsValue(l, r);
                case NEQ: return !equalsValue(l, r);
                case LT: return toLong(l) < toLong(r);
                case LTE: return toLong(l) <= toLong(r);
                case GT: return toLong(l) > toLong(r);
                case GTE: return toLong(l) >= toLong(r);
                default: throw new EvalException("Unsupported binary operator: " + b.op);
            }
        }
        if (e instanceof IndexExpr) {
            Object target = evalExpr(((IndexExpr) e).target);
            int idx = (int) toLong(evalExpr(((IndexExpr) e).index));
            if (target instanceof List) {
                List<?> list = (List<?>) target;
                if (idx < 0 || idx >= list.size()) throw new EvalException("Index out of bounds: " + idx);
                return list.get(idx);
            }
            if (target instanceof String) {
                String s = (String) target;
                if (idx < 0 || idx >= s.length()) throw new EvalException("String index out of bounds: " + idx);
                return String.valueOf(s.charAt(idx));
            }
            throw new EvalException("Value is not indexable");
        }
        if (e instanceof CallExpr) {
            CallExpr c = (CallExpr) e;
            List<Object> args = new ArrayList<>();
            for (Expr a : c.args) args.add(evalExpr(a));
            return invokeFunction(c.name, args);
        }
        throw new EvalException("Unknown expression");
    }

    private Object invokeFunction(String name, List<Object> args) {
        if ("len".equals(name)) {
            if (args.size() != 1) throw new EvalException("len() expects 1 argument");
            Object v = args.get(0);
            if (v instanceof String) return (long) ((String) v).length();
            if (v instanceof List) return (long) ((List<?>) v).size();
            throw new EvalException("len() unsupported type");
        }
        if ("str".equals(name)) {
            if (args.size() != 1) throw new EvalException("str() expects 1 argument");
            return stringify(args.get(0));
        }
        if ("import".equals(name)) {
            if (args.size() != 1) throw new EvalException("import() expects 1 argument");
            String path = stringify(args.get(0));
            try {
                loadFile(path);
                return true;
            } catch (IOException e) {
                throw new EvalException("Failed to import " + path + ": " + e.getMessage());
            }
        }
        if ("pack_bundle".equals(name)) {
            if (args.size() < 3) throw new EvalException("pack_bundle() expects at least 3 arguments");
            String rt = stringify(args.get(0));
            String dst = stringify(args.get(1));
            String src = stringify(args.get(2));
            String rec = "runtime=" + rt + ";src=" + src + ";dst=" + dst;
            bundleRequests.add(rec);
            outputSink.println("[pack_bundle host request] " + rec);
            return "MIMI_BUNDLE_REQUEST:" + dst;
        }

        FnDef fn = functions.get(name);
        if (fn == null) throw new EvalException("Unknown function: " + name);
        if (args.size() != fn.params.size()) {
            throw new EvalException("Function " + name + " expects " + fn.params.size() + " args, got " + args.size());
        }

        Map<String, Object> frame = new HashMap<>();
        for (int i = 0; i < fn.params.size(); i++) {
            frame.put(fn.params.get(i), args.get(i));
        }
        paramFrames.push(frame);
        Object result = null;
        try {
            execBlock(fn.body);
        } catch (ReturnSignal ret) {
            result = ret.value;
        } finally {
            paramFrames.pop();
        }

        if ("Mimi_host_call".equals(name) && bridge != null && result instanceof String) {
            result = bridge.routeIfEnvelope((String) result);
        }
        return result;
    }

    private Object getVar(String name) {
        if (!paramFrames.isEmpty()) {
            Map<String, Object> top = paramFrames.peek();
            if (top.containsKey(name)) return top.get(name);
        }
        if (globals.containsKey(name)) return globals.get(name);
        throw new EvalException("Undefined variable: " + name);
    }

    private void setVar(String name, Object value) {
        if (!paramFrames.isEmpty()) {
            Map<String, Object> top = paramFrames.peek();
            if (top.containsKey(name)) {
                top.put(name, value);
                return;
            }
        }
        globals.put(name, value);
    }

    private static boolean isTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Long) return (Long) v != 0L;
        if (v instanceof String) return !((String) v).isEmpty();
        if (v instanceof List) return !((List<?>) v).isEmpty();
        return true;
    }

    private static boolean equalsValue(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.equals(b);
    }

    private static long toLong(Object v) {
        if (v instanceof Long) return (Long) v;
        if (v instanceof Integer) return ((Integer) v).longValue();
        throw new EvalException("Expected integer, got: " + (v == null ? "null" : v.getClass().getSimpleName()));
    }

    public static String stringify(Object v) {
        if (v == null) return "null";
        if (v instanceof List) {
            List<?> list = (List<?>) v;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(stringify(list.get(i)));
            }
            sb.append("]");
            return sb.toString();
        }
        return String.valueOf(v);
    }

    private static List<Token> tokenize(String src) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        int line = 1;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r') { i++; continue; }
            if (c == '\n') { line++; i++; continue; }
            if (c == '#') {
                while (i < n && src.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"') {
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n && src.charAt(i) != '"') {
                    char ch = src.charAt(i++);
                    if (ch == '\\' && i < n) {
                        char esc = src.charAt(i++);
                        if (esc == 'n') sb.append('\n');
                        else if (esc == 't') sb.append('\t');
                        else if (esc == 'r') sb.append('\r');
                        else sb.append(esc);
                    } else {
                        if (ch == '\n') line++;
                        sb.append(ch);
                    }
                }
                if (i >= n) throw new EvalException("Unterminated string at line " + line);
                i++;
                out.add(new Token(TokType.STRING, sb.toString(), line));
                continue;
            }
            if (c >= '0' && c <= '9') {
                int start = i;
                while (i < n && src.charAt(i) >= '0' && src.charAt(i) <= '9') i++;
                out.add(new Token(TokType.NUMBER, src.substring(start, i), line));
                continue;
            }
            if (isIdentStart(c)) {
                int start = i;
                while (i < n && isIdentPart(src.charAt(i))) i++;
                out.add(new Token(TokType.IDENT, src.substring(start, i), line));
                continue;
            }
            if (i + 1 < n) {
                String two = src.substring(i, i + 2);
                if ("==".equals(two)) { out.add(new Token(TokType.EQEQ, two, line)); i += 2; continue; }
                if ("!=".equals(two)) { out.add(new Token(TokType.NEQ, two, line)); i += 2; continue; }
                if ("<=".equals(two)) { out.add(new Token(TokType.LTE, two, line)); i += 2; continue; }
                if (">=".equals(two)) { out.add(new Token(TokType.GTE, two, line)); i += 2; continue; }
                if ("&&".equals(two)) { out.add(new Token(TokType.ANDAND, two, line)); i += 2; continue; }
                if ("||".equals(two)) { out.add(new Token(TokType.OROR, two, line)); i += 2; continue; }
            }
            switch (c) {
                case '(': out.add(new Token(TokType.LPAREN, "(", line)); break;
                case ')': out.add(new Token(TokType.RPAREN, ")", line)); break;
                case '{': out.add(new Token(TokType.LBRACE, "{", line)); break;
                case '}': out.add(new Token(TokType.RBRACE, "}", line)); break;
                case '[': out.add(new Token(TokType.LBRACKET, "[", line)); break;
                case ']': out.add(new Token(TokType.RBRACKET, "]", line)); break;
                case ',': out.add(new Token(TokType.COMMA, ",", line)); break;
                case '+': out.add(new Token(TokType.PLUS, "+", line)); break;
                case '-': out.add(new Token(TokType.MINUS, "-", line)); break;
                case '*': out.add(new Token(TokType.STAR, "*", line)); break;
                case '/': out.add(new Token(TokType.SLASH, "/", line)); break;
                case '=': out.add(new Token(TokType.EQ, "=", line)); break;
                case '<': out.add(new Token(TokType.LT, "<", line)); break;
                case '>': out.add(new Token(TokType.GT, ">", line)); break;
                case '!': out.add(new Token(TokType.BANG, "!", line)); break;
                default: throw new EvalException("Unexpected character '" + c + "' at line " + line);
            }
            i++;
        }
        out.add(new Token(TokType.EOF, "", line));
        return out;
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int pos = 0;

        Parser(List<Token> tokens) { this.tokens = tokens; }

        private Token peek() { return tokens.get(pos); }
        private Token peekNext() { return pos + 1 < tokens.size() ? tokens.get(pos + 1) : tokens.get(tokens.size() - 1); }
        private Token advance() { return tokens.get(pos++); }
        private boolean match(TokType t) { if (peek().type == t) { pos++; return true; } return false; }
        private Token expect(TokType t, String msg) {
            if (peek().type != t) throw new EvalException(msg + " at line " + peek().line + " (got " + peek().text + ")");
            return advance();
        }

        List<Stmt> parseProgram() {
            List<Stmt> out = new ArrayList<>();
            while (peek().type != TokType.EOF) {
                out.add(parseStmt());
            }
            return out;
        }

        private List<Stmt> parseBlock() {
            expect(TokType.LBRACE, "Expected '{'");
            List<Stmt> out = new ArrayList<>();
            while (peek().type != TokType.RBRACE && peek().type != TokType.EOF) {
                out.add(parseStmt());
            }
            expect(TokType.RBRACE, "Expected '}'");
            return out;
        }

        private Stmt parseStmt() {
            Token t = peek();
            if (t.type == TokType.IDENT) {
                if ("fn".equals(t.text)) {
                    advance();
                    String name = expect(TokType.IDENT, "Expected function name").text;
                    expect(TokType.LPAREN, "Expected '('");
                    List<String> params = new ArrayList<>();
                    if (peek().type != TokType.RPAREN) {
                        do {
                            params.add(expect(TokType.IDENT, "Expected parameter name").text);
                        } while (match(TokType.COMMA));
                    }
                    expect(TokType.RPAREN, "Expected ')'");
                    return new FnStmt(new FnDef(name, params, parseBlock()));
                }
                if ("if".equals(t.text)) {
                    advance();
                    expect(TokType.LPAREN, "Expected '(' after if");
                    Expr cond = parseOr();
                    expect(TokType.RPAREN, "Expected ')'");
                    List<Stmt> thenB = parseBlock();
                    List<Stmt> elseB = null;
                    if (peek().type == TokType.IDENT && "else".equals(peek().text)) {
                        advance();
                        if (peek().type == TokType.IDENT && "if".equals(peek().text)) {
                            elseB = new ArrayList<>();
                            elseB.add(parseStmt());
                        } else {
                            elseB = parseBlock();
                        }
                    }
                    return new IfStmt(cond, thenB, elseB);
                }
                if ("while".equals(t.text)) {
                    advance();
                    expect(TokType.LPAREN, "Expected '(' after while");
                    Expr cond = parseOr();
                    expect(TokType.RPAREN, "Expected ')'");
                    return new WhileStmt(cond, parseBlock());
                }
                if ("return".equals(t.text)) {
                    advance();
                    if (peek().type == TokType.RBRACE || peek().type == TokType.EOF) {
                        return new ReturnStmt(null);
                    }
                    return new ReturnStmt(parseOr());
                }
                if ("print".equals(t.text)) {
                    advance();
                    return new PrintStmt(parseOr());
                }
                if ("import".equals(t.text) && peekNext().type == TokType.LPAREN) {
                    advance();
                    expect(TokType.LPAREN, "Expected '('");
                    String path = expect(TokType.STRING, "Expected import path string").text;
                    expect(TokType.RPAREN, "Expected ')'");
                    return new ImportStmt(path);
                }
                if (peekNext().type == TokType.EQ) {
                    String name = advance().text;
                    advance();
                    return new AssignStmt(name, parseOr());
                }
            }
            return new ExprStmt(parseOr());
        }

        private Expr parseOr() {
            Expr left = parseAnd();
            while (match(TokType.OROR)) left = new BinaryExpr(TokType.OROR, left, parseAnd());
            return left;
        }

        private Expr parseAnd() {
            Expr left = parseEquality();
            while (match(TokType.ANDAND)) left = new BinaryExpr(TokType.ANDAND, left, parseEquality());
            return left;
        }

        private Expr parseEquality() {
            Expr left = parseComparison();
            while (peek().type == TokType.EQEQ || peek().type == TokType.NEQ) {
                TokType op = advance().type;
                left = new BinaryExpr(op, left, parseComparison());
            }
            return left;
        }

        private Expr parseComparison() {
            Expr left = parseAdd();
            while (peek().type == TokType.LT || peek().type == TokType.LTE || peek().type == TokType.GT || peek().type == TokType.GTE) {
                TokType op = advance().type;
                left = new BinaryExpr(op, left, parseAdd());
            }
            return left;
        }

        private Expr parseAdd() {
            Expr left = parseMul();
            while (peek().type == TokType.PLUS || peek().type == TokType.MINUS) {
                TokType op = advance().type;
                left = new BinaryExpr(op, left, parseMul());
            }
            return left;
        }

        private Expr parseMul() {
            Expr left = parseUnary();
            while (peek().type == TokType.STAR || peek().type == TokType.SLASH) {
                TokType op = advance().type;
                left = new BinaryExpr(op, left, parseUnary());
            }
            return left;
        }

        private Expr parseUnary() {
            if (match(TokType.MINUS)) return new UnaryExpr(TokType.MINUS, parseUnary());
            if (match(TokType.BANG)) return new UnaryExpr(TokType.BANG, parseUnary());
            return parsePostfix();
        }

        private Expr parsePostfix() {
            Expr expr = parsePrimary();
            while (match(TokType.LBRACKET)) {
                Expr idx = parseOr();
                expect(TokType.RBRACKET, "Expected ']'");
                expr = new IndexExpr(expr, idx);
            }
            return expr;
        }

        private Expr parsePrimary() {
            Token t = peek();
            if (match(TokType.NUMBER)) return new LitExpr(Long.parseLong(t.text));
            if (match(TokType.STRING)) return new LitExpr(t.text);
            if (match(TokType.LPAREN)) {
                Expr inner = parseOr();
                expect(TokType.RPAREN, "Expected ')'");
                return inner;
            }
            if (match(TokType.LBRACKET)) {
                List<Expr> items = new ArrayList<>();
                if (peek().type != TokType.RBRACKET) {
                    do {
                        items.add(parseOr());
                    } while (match(TokType.COMMA));
                }
                expect(TokType.RBRACKET, "Expected ']'");
                return new ListExpr(items);
            }
            if (match(TokType.IDENT)) {
                if ("true".equals(t.text)) return new LitExpr(Boolean.TRUE);
                if ("false".equals(t.text)) return new LitExpr(Boolean.FALSE);
                if ("null".equals(t.text)) return new LitExpr(null);
                if (match(TokType.LPAREN)) {
                    List<Expr> args = new ArrayList<>();
                    if (peek().type != TokType.RPAREN) {
                        do {
                            args.add(parseOr());
                        } while (match(TokType.COMMA));
                    }
                    expect(TokType.RPAREN, "Expected ')'");
                    return new CallExpr(t.text, args);
                }
                return new VarExpr(t.text);
            }
            throw new EvalException("Unexpected token '" + t.text + "' at line " + t.line);
        }
    }
}
