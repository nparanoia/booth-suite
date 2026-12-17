package com.booth.agent.tool;

import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/** 本地高精度四则运算工具：用于多件商品退款小计、多单合并退款总额与换货差价核算。 */
@Component
public class CalculateTool implements AgentTool {

    private static final int MAX_EXPRESSION_LENGTH = 200;
    private static final int INTERNAL_DIV_SCALE = 6;

    @Override
    public String name() {
        return ToolNames.CALCULATE;
    }

    @Override
    public String description() {
        return "精确计算多件商品退款小计、多单合并退款总额或换货差价，支持加减乘除与括号四则运算。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of(
                "expression", Schemas.string("纯数字四则运算表达式，如 (499.29 + 184.13) - (452.28 + 195.15)")
        ), List.of("expression"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("expression");
    }

    @Override
    public String validate(Map<String, Object> args) {
        String expr = Args.text(args, "expression");
        if (!StringUtils.hasText(expr)) {
            return "请提供待计算的算术表达式（expression）";
        }
        if (expr.length() > MAX_EXPRESSION_LENGTH) {
            return "表达式长度不能超过 " + MAX_EXPRESSION_LENGTH + " 个字符";
        }
        if (!expr.matches("^[0-9+\\-*/().\\s]+$")) {
            return "表达式仅允许包含数字、小数点、空格、括号及加减乘除运算符";
        }
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        String expr = Args.text(args, "expression");
        BigDecimal value;
        try {
            Parser parser = new Parser(expr);
            value = parser.parse();
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw ToolExecutionException.ready(
                    ToolErrorKind.PARAM,
                    40001,
                    "表达式无法计算（请检查括号或除数是否为 0）"
            );
        }
        String formatted = formatDecimal(value);
        return new ToolResult("计算结果：" + expr + " = " + formatted, null, List.of());
    }

    private static String formatDecimal(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() > 2) {
            stripped = stripped.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        }
        if (stripped.scale() < 0) {
            stripped = stripped.setScale(0, RoundingMode.UNNECESSARY);
        }
        return stripped.toPlainString();
    }

    /** 递归下降解析器，严格只处理加减乘除、一元正负号与括号。 */
    private static final class Parser {
        private final String input;
        private int pos;

        Parser(String input) {
            this.input = input;
        }

        BigDecimal parse() {
            BigDecimal result = parseExpression();
            skipWhitespace();
            if (pos < input.length()) {
                throw new IllegalArgumentException("unexpected trailing character");
            }
            return result;
        }

        private BigDecimal parseExpression() {
            BigDecimal left = parseTerm();
            while (true) {
                skipWhitespace();
                if (match('+')) {
                    left = left.add(parseTerm(), MathContext.DECIMAL64);
                } else if (match('-')) {
                    left = left.subtract(parseTerm(), MathContext.DECIMAL64);
                } else {
                    return left;
                }
            }
        }

        private BigDecimal parseTerm() {
            BigDecimal left = parseFactor();
            while (true) {
                skipWhitespace();
                if (match('*')) {
                    left = left.multiply(parseFactor(), MathContext.DECIMAL64);
                } else if (match('/')) {
                    BigDecimal divisor = parseFactor();
                    if (divisor.compareTo(BigDecimal.ZERO) == 0) {
                        throw new ArithmeticException("division by zero");
                    }
                    left = left.divide(divisor, INTERNAL_DIV_SCALE, RoundingMode.HALF_UP);
                } else {
                    return left;
                }
            }
        }

        private BigDecimal parseFactor() {
            skipWhitespace();
            if (match('+')) {
                return parseFactor();
            }
            if (match('-')) {
                return parseFactor().negate(MathContext.DECIMAL64);
            }
            if (match('(')) {
                BigDecimal inner = parseExpression();
                skipWhitespace();
                if (!match(')')) {
                    throw new IllegalArgumentException("missing closing parenthesis");
                }
                return inner;
            }
            return parseNumber();
        }

        private BigDecimal parseNumber() {
            skipWhitespace();
            int start = pos;
            boolean sawDigit = false;
            boolean sawDot = false;
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c >= '0' && c <= '9') {
                    sawDigit = true;
                    pos++;
                } else if (c == '.' && !sawDot) {
                    sawDot = true;
                    pos++;
                } else {
                    break;
                }
            }
            if (!sawDigit) {
                throw new IllegalArgumentException("expected number at " + start);
            }
            return new BigDecimal(input.substring(start, pos));
        }

        private void skipWhitespace() {
            while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        private boolean match(char expected) {
            if (pos < input.length() && input.charAt(pos) == expected) {
                pos++;
                return true;
            }
            return false;
        }
    }
}
