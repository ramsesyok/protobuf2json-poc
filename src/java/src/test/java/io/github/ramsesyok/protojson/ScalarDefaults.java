// =====================================================================================================
// ScalarDefaults: テストの期待値を読みやすくするための道具(テストそのものではない)
// =====================================================================================================
//
// 【なぜ必要か】
//   ProtoJsonPrinter は、presence の無いスカラー(proto3 の通常のフィールド)をデフォルト値(0 / 空文字 / false /
//   先頭の enum)でも常に出力し、空の repeated も [] で出力する。テスト用の AllTypes にはそのようなフィールドが多いので、
//   どのテストの出力にも "fInt64":0,"fSint64":0,...,"rInt64":[],... が並び、そのテストで確かめたい部分が埋もれてしまう。
//
//   そこで、「デフォルト値を出力すること」そのものを確かめるテスト(ProtoJsonPrinterTest の Presence など)以外では、
//   この道具で出力から「presence の無いスカラーで、値がデフォルト値のキー」と「空の repeated のキー」を取り除いてから比べる。
//
// 【取り除くもの・残すもの】
//   取り除く: presence の無い単数のスカラーで、値が 0 / 0.0 / "" / false / "0"(uint64・fixed64)/
//             番号 0 の enum の名前 / null(google.protobuf.NullValue)のキー、空の repeated([])のキー
//   残す    : optional・oneof・message のフィールド(presence を持つので、出力されていれば意味がある)、要素のある repeated、
//             -0.0(デフォルト値の 0.0 とは別の値)、Well-Known Types(Any など)の中身
// =====================================================================================================

package io.github.ramsesyok.protojson;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;

/** ProtoJsonPrinter の出力から、presence の無いスカラーのデフォルト値と空の repeated のキーを取り除く(テストの期待値を短く書くため)。 */
final class ScalarDefaults {

    private static final JsonFactory FACTORY = new JsonFactory();

    private ScalarDefaults() {
    }

    /**
     * @param json       ProtoJsonPrinter が出力した JSON
     * @param descriptor その JSON のメッセージの型
     * @return デフォルト値のキーを取り除いた JSON(数値の表記・キーの順序はそのまま)
     */
    static String strip(String json, Descriptor descriptor) {
        StringWriter out = new StringWriter();
        try (JsonParser p = FACTORY.createParser(json);
             JsonGenerator g = FACTORY.createGenerator(out)) {
            p.nextToken();
            copyMessage(p, g, descriptor);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    /** メッセージ 1 つ分を書き写す。デフォルト値のスカラーは飛ばす。入れ子のメッセージは再帰呼び出しで書き写す。 */
    private static void copyMessage(JsonParser p, JsonGenerator g, Descriptor d) throws IOException {
        if (p.currentToken() != JsonToken.START_OBJECT || MessageLayout.isWellKnownType(d)) {
            copyValue(p, g); // Well-Known Types は中を見ずにそのまま
            return;
        }
        g.writeStartObject();
        while (p.nextToken() == JsonToken.FIELD_NAME) {
            String name = p.currentName();
            FieldDescriptor f = findByJsonName(d, name);
            p.nextToken();
            if (!f.isRepeated() && !f.hasPresence() && isDefault(p, f)) {
                continue; // スカラーの値は 1 トークンなので、飛ばすにはキーを書かないだけでよい
            }
            if (f.isRepeated() && p.nextToken() == JsonToken.END_ARRAY) {
                continue; // 空の repeated([])も飛ばす(p は ] まで進めてある)
            }
            g.writeFieldName(name);
            if (f.isRepeated()) {
                // ここでは p は配列の最初の要素を指している
                g.writeStartArray();
                do {
                    copyElement(p, g, f);
                } while (p.nextToken() != JsonToken.END_ARRAY);
                g.writeEndArray();
            } else {
                copyElement(p, g, f);
            }
        }
        g.writeEndObject();
    }

    private static void copyElement(JsonParser p, JsonGenerator g, FieldDescriptor f) throws IOException {
        if (f.getType() == FieldDescriptor.Type.MESSAGE) {
            copyMessage(p, g, f.getMessageType());
        } else {
            copyValue(p, g);
        }
    }

    /** 今のトークンが、フィールド f のデフォルト値の JSON 表現かどうか。 */
    private static boolean isDefault(JsonParser p, FieldDescriptor f) throws IOException {
        return switch (p.currentToken()) {
            case VALUE_NUMBER_INT -> "0".equals(p.getText());
            case VALUE_NUMBER_FLOAT -> "0.0".equals(p.getText());   // -0.0 は別の値なので残す
            case VALUE_FALSE, VALUE_NULL -> true;                     // null は google.protobuf.NullValue
            case VALUE_STRING -> switch (f.getType()) {
                case STRING, BYTES -> p.getText().isEmpty();
                case UINT64, FIXED64 -> "0".equals(p.getText());
                case ENUM -> f.getEnumType().findValueByNumber(0).getName().equals(p.getText());
                default -> false;
            };
            default -> false;
        };
    }

    /** 値を 1 つ(オブジェクト・配列なら丸ごと)コピーする。数値は元の表記を保つ。 */
    private static void copyValue(JsonParser p, JsonGenerator g) throws IOException {
        JsonToken t = p.currentToken();
        switch (t) {
            case START_OBJECT -> {
                g.writeStartObject();
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    g.writeFieldName(p.currentName());
                    p.nextToken();
                    copyValue(p, g);
                }
                g.writeEndObject();
            }
            case START_ARRAY -> {
                g.writeStartArray();
                while (p.nextToken() != JsonToken.END_ARRAY) {
                    copyValue(p, g);
                }
                g.writeEndArray();
            }
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> g.writeNumber(p.getText());
            case VALUE_STRING -> g.writeString(p.getText());
            case VALUE_TRUE, VALUE_FALSE -> g.writeBoolean(t == JsonToken.VALUE_TRUE);
            case VALUE_NULL -> g.writeNull();
            default -> throw new IllegalStateException("unexpected token " + t);
        }
    }

    private static FieldDescriptor findByJsonName(Descriptor d, String jsonName) {
        for (FieldDescriptor f : d.getFields()) {
            if (f.getJsonName().equals(jsonName)) {
                return f;
            }
        }
        throw new IllegalStateException("no field with json_name " + jsonName + " in " + d.getFullName());
    }
}
