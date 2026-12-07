# Grammar for Chapter 33

English | [日本語](33-grammar.ja.md)

The handwritten recursive-descent implementation lives in
[`com.seaofnodes.simple.parser`](../src/main/java/com/seaofnodes/simple/parser/).
The production-to-code map below the grammar describes where syntax ends and
name resolution or graph construction begins. This grammar documents the
language; it is not input to a parser generator.

`int` is an alias for `i32`; `i64` explicitly selects 64-bit integer storage.
This alias does not change literal inference or intermediate arithmetic.

Integer literals use decimal (`42`), leading-zero octal (`052`), or hexadecimal
(`0x2a`, `0X2A`). Octal digits are 0–7; `08` and `09` are errors. Hexadecimal
and octal literals can spell any 64-bit bit pattern: the high bit gives the
usual signed value, so `0xffffffffffffffff` is -1. Decimal literals retain
their signed 64-bit limit. Floating literals remain decimal, including forms
such as `012.5` and `012f`. A radix prefix does not change integer inference
or storage width.

```antlrv4
grammar SimpleLanguage;

// Name lookup, assignable operands, type compatibility, and access permissions
// are checked by the compiler in addition to these syntax rules.
// A file is a compilation unit; its path supplies its namespace.
// Qualified names resolve nested types and other units without an import keyword.
program : statement* EOF ;

block : '{' statement* '}' ;

statement
    : block
    | returnStatement
    | ifStatement
    | whileStatement
    | forStatement
    | breakStatement
    | continueStatement
    | structDeclaration
    | declaration ';'
    | assignment ';'
    | ';'
    ;

returnStatement   : 'return' assignment ';' ;
ifStatement       : 'if' '(' assignment ')' statement ('else' statement)? ;
whileStatement    : 'while' '(' assignment ')' statement ;
breakStatement    : 'break' ';' ;
continueStatement : 'continue' ';' ;

forStatement
    : 'for' '(' (declaration | assignment)? ';' assignment? ';' assignment? ')' statement
    ;

structDeclaration : 'struct' IDENTIFIER '{' structMember* '}' ';' ;
structMember : constructorDeclaration | methodDeclaration | statement ;

// The constructor name must match the enclosing struct's name.
constructorDeclaration : 'new' IDENTIFIER '=' constructorExpression ';' ;
constructorExpression : '{' constructorParameterList? '->' statement* '}' ;
constructorParameterList : (constructorParameter ','?)+ ;
constructorParameter : type '^'? bindingModifier? IDENTIFIER ;
// ^ accepts an unfinished struct reference; ? independently permits null.
// Only self may be read while incomplete; ^ arguments may be stored/forwarded.
// A new result is incomplete iff an actual argument is. See ../../chapter29/README.md#incomplete-types.

// A method is an ordinary fixed function binding in a struct definition.
// The compiler supplies self; it is not written in parameterList.
// Function types and expressions both receive their implicit receiver here.
// Global functions use their owning class singleton as self.
methodDeclaration : 'val' bindingModifier? memberName '=' functionExpression ';' ;
memberName : IDENTIFIER | primitiveType ;

declaration : declarationType binding (',' binding)* ;
declarationType : type | 'var' | 'val' ;
binding : bindingModifier? IDENTIFIER ('=' initializer)? ;
// At class/struct member scope, memberName also permits primitive type names.
// Ordinary locals and parameters still require a non-keyword IDENTIFIER.
bindingModifier : '!' | '~' ;
// A declaration initializer consisting of the string "C" declares an extern
// symbol: a function, or explicit numeric native storage. Ordinary strings
// elsewhere are array-valued expressions.
// `i32 ~EIO = "C"` promises immutable native storage, initialized outside
// Simple. The value need not be known to the compiler. Without `~`, numeric
// native storage remains writable. External fields occupy no class-object slot.
initializer : assignment ;

// The prefix qualifies the named struct reference, not an enclosing array.
// Each [] / [~] suffix qualifies its own array layer. ? requires a reference.
type
    : functionType
    | primitiveType typeSuffix*
    | accessModifier? typeName typeSuffix*
    ;
accessModifier : '!' | '~' ;
typeSuffix : '?' | '[]' | '[~]' ;
typeName : IDENTIFIER ('.' IDENTIFIER)* ;

primitiveType
    : 'int' | 'i8' | 'i16' | 'i32' | 'i64'
    | 'u1' | 'u8' | 'u16' | 'u32' | 'byte' | 'bool'
    | 'flt' | 'f32' | 'f64'
    ;

assignment : expression (assignmentOperator assignment)? ;
assignmentOperator
    : '=' | '+=' | '-=' | '*=' | '/=' | '%=' | '&=' | '|=' | '^='
    | '<<=' | '>>=' | '>>>='
    ;

expression : logicalExpression ('?' assignment (':' assignment)?)? ;

// Both logical operators short-circuit and associate to the right here.
logicalExpression : bitwiseExpression (('&&' | '||') logicalExpression)? ;

bitwiseExpression
    : equalityExpression (('&' | '|' | '^') equalityExpression)*
    ;

equalityExpression : comparisonExpression (('==' | '!=') comparisonExpression)* ;

// Chained comparisons test adjacent operands and short-circuit. A chain must
// keep its direction; equality has lower precedence and does not join a chain.
comparisonExpression
    : shiftExpression
      ( (('<' | '<=') shiftExpression)+ | (('>' | '>=') shiftExpression)+ )?
    ;

shiftExpression
    : additiveExpression (('<<' | '>>' | '>>>') additiveExpression)*
    ;

additiveExpression
    : multiplicativeExpression (('+' | '-') multiplicativeExpression)*
    ;

multiplicativeExpression
    : unaryExpression (('*' | '/' | '%') unaryExpression)*
    ;

unaryExpression
    : ('-' | '!') unaryExpression
    | updateOperator IDENTIFIER
    | postfixExpression
    ;

// Prefix updates require a local name; postfix updates also allow fields
// and array elements. All updates require an assignable operand.
updateOperator : '++' | '--' ;
postfixExpression : primaryExpression postfixSuffix* updateOperator? ;
postfixSuffix : '.' memberName | '[' assignment ']' | '#' | callSuffix | methodCallSuffix ;

// For a fixed function-valued member, object.name(args) passes object as self.
// This overlaps ordinary field selection followed by a call syntactically;
// name/type resolution determines which call form applies.
methodCallSuffix : '.' memberName callSuffix ;

primaryExpression
    : INTEGER_LITERAL
    | FLOAT_LITERAL
    | stringExpression
    | CHARACTER_LITERAL
    | 'true'
    | 'false'
    | 'null'
    | IDENTIFIER
    | '(' assignment ')'
    | newExpression
    | functionExpression
    ;

// A function is an expression bound with an ordinary declaration.
// Its last statement supplies the implicit result; return can exit earlier.
functionExpression : '{' parameterList? '->' statement* '}' ;
parameterList : (parameter ','?)+ ;
parameter : type bindingModifier? IDENTIFIER ;

// Function types have unnamed, space-separated argument types.
// {int} is the zero-argument type; its function expression still uses ->.
functionType
    : '{' type+ '->' type '}' '?'?
    | '{' type '}' '?'?
    ;

callSuffix : '(' argumentList? ')' ;
argumentList : assignment (',' assignment)* ','? ;

// Allocation invokes the declared constructor; inline initializer blocks from
// earlier chapters are replaced by constructor arguments.
newExpression
    : 'new' type ('[' '~'? assignment ']' arrayInitializer? | arrayInitializer | callSuffix)?
    ;
// With no explicit length, type must end in [] or [~] and the initializer is a list.
arrayInitializer
    : '{' (assignment (',' assignment)* ','?)? '}'
    | '{' ('int' | 'i32' | 'i64' | 'u32') IDENTIFIER '->' statement* '}'
    ;

INTEGER_LITERAL : [1-9] DIGIT* | '0' [0-7]* | '0' [xX] HEX_DIGIT+ ;
// The f suffix also accepts an integer-shaped token, e.g. 12f.
FLOAT_LITERAL : DIGIT+ ('.' DIGIT* ('e' DIGIT+)? | 'e' '-'? DIGIT+) 'f'?
              | DIGIT+ 'f' ;
// String text uses a lexical mode: whitespace/comments are literal here.
// Interpolation re-enters the ordinary expression grammar, recursively.
stringExpression : '"' (STRING_TEXT | ESCAPE | '%%' | interpolation)* '"' ;
interpolation : '%' format? '(' assignment ')' ;
format : FORMAT_FLAG* FORMAT_WIDTH? ('.' FORMAT_WIDTH?)? FORMAT_KIND TIME_STYLE? ;
// Flags: - + space # 0. Width/precision: decimal digits, no expressions.
// Kinds: d i u o x X f F e E g G a A c s b t.
// TIME_STYLE: F r R M D T, allowed only after t; default F (ISO UTC).
// Time styles: ISO, 12-hour, 24-hour, elapsed MM:SS.mmm, DD/MM/YY, HH:MM:SS.
// Duplicate/inapplicable flags and precision on c/b/t are rejected.
// Time accepts width and left alignment only; see time.md.
// STRING_TEXT excludes double quote, backslash, and percent.
CHARACTER_LITERAL : '\'' (ESCAPE | ~['\\]) '\'' ;
fragment ESCAPE : '\\' [0ntr\\'"%] ;
IDENTIFIER : NON_DIGIT (NON_DIGIT | DIGIT)* ;
fragment NON_DIGIT : [a-zA-Z_] ;
fragment DIGIT : [0-9] ;
fragment HEX_DIGIT : [0-9a-fA-F] ;
WHITESPACE : [ \t\r\n]+ -> skip ;
LINE_COMMENT : '//' ~[\r\n]* -> skip ;
BLOCK_COMMENT : '/*' .*? '*/' -> skip ;
```

## Reading the parser alongside the grammar

All paths below are within `src/main/java/com/seaofnodes/simple/parser/`.
The components share one `Parser` instance containing the cursor, active scope,
compilation unit, and graph utilities. They are package-private collaborators;
there is no inheritance chain, AST, or additional compiler pass.

| Productions | Implementation |
| --- | --- |
| `program` | [`Parser.parse`](../src/main/java/com/seaofnodes/simple/parser/Parser.java): establish the source-unit scope, parse its initializer, resolve remaining file names, publish its class |
| `statement`, `block`, loops, jumps, `returnStatement` | [`Statements`](../src/main/java/com/seaofnodes/simple/parser/Statements.java), starting at `parseStatement` |
| `declaration`, `binding`, `bindingModifier` | [`Declarations`](../src/main/java/com/seaofnodes/simple/parser/Declarations.java): declaration/expression lookahead, then each binding and initializer |
| `structDeclaration`, `constructorDeclaration` | [`Structs`](../src/main/java/com/seaofnodes/simple/parser/Structs.java), starting at `parseStruct` and `parseConstructorDeclaration`; field discovery and initialization checks follow these entry points |
| `type`, `typeName`, `functionType` | [`Types`](../src/main/java/com/seaofnodes/simple/parser/Types.java): `parseType` and `parseFunctionType`; qualified-name lookup lives in `typeName`, `dottedName`, and `rootedName` |
| `assignment` through `primaryExpression` | [`Expressions`](../src/main/java/com/seaofnodes/simple/parser/Expressions.java): `parseAssignment`, `parseExpression`, `parseLogical`, `parseBitwise`, `parseEquality`, `parseComparison`, `parseShift`, `parseAddition`, `parseMultiplication`, `parseUnary`, `parsePrimary` |
| `postfixExpression`, member selection and updates | `Expressions.parsePostfix` / `parsePostfixMethod` dispatch to [`References.parseField`](../src/main/java/com/seaofnodes/simple/parser/References.java); `References.parseName` handles bare names, implicit receivers, and forward references |
| `functionExpression`, `parameterList`, calls, `argumentList` | [`Functions`](../src/main/java/com/seaofnodes/simple/parser/Functions.java): `parseFunction`, `parseConstructor`, shared `parameters` and `arguments`, then `parseBody` |
| `newExpression`, `arrayInitializer` | [`Allocations.parseNew`](../src/main/java/com/seaofnodes/simple/parser/Allocations.java), [`ArrayInitializers`](../src/main/java/com/seaofnodes/simple/parser/ArrayInitializers.java); private initialization, list checks, and generator loops |
| `stringExpression`, `interpolation` | [`Strings.parse`](../src/main/java/com/seaofnodes/simple/parser/Strings.java), using `Lexer.stringPart` / `stringFormat`; normal expression parsing resumes inside each interpolation |
| Literals, identifiers, comments, token matching | [`Lexer`](../src/main/java/com/seaofnodes/simple/parser/Lexer.java); it also supplies source-location snapshots used by diagnostics and serialized IR |

`ControlFlow` shares guarded scope merging between `if`, `?:`, `&&`, and `||`.
`Conversions` shares binding, field, and result conversions. These
operations are compiler semantics rather than additional grammar productions.
`Parser` retains the type registry and the small control/memory/peephole helpers
used by several productions and by the rest of the compiler.

There are a few deliberate differences between a syntax-only parser and this
one-pass IR builder:

- A statement beginning with `{` might be a block or a function-type binding.
  `Declarations` and `Types` use speculative parsing and cursor restore;
  qualified type lookup also stops before a suffix that belongs to an expression.
- `References` resolves bare fields through their receiver, so assignments,
  reads, and updates share the field-access path, including inside the owning
  initializer. Both class and instance declarations emit Stores in source
  order; helper calls see the preceding writes and subsequent reads see the
  helpers' effects. Instance defaults run once per instance. Class fields use
  public alias memory; an instance under construction uses its private memory.
  Lexically local bindings use SSA; file-level bindings are class fields.
  Global functions receive their owning class singleton as `self`, including
  when invoked through a callback. Instance methods receive their object.
- `for` updates are scanned first and parsed after the body, where their effects
  belong. Explicit constructor bodies are scanned first and parsed after field
  discovery, so later fields have local slots. Both use `Lexer.skipTo`, which
  ignores delimiters inside comments and quoted text.
- `Structs.parseInitializer` parses a file or struct body as a function while
  discovering fields. `declareField` emits both kinds of field initialization;
  `finishInitializer` closes their types without emitting deferred Stores.
  `Functions.parseBody` owns function scope/return construction.

The syntax chart does not describe all name/type restrictions. In particular,
prefix updates require an already-known non-pointer binding, and a private-class
privacy policy is separate from recognizing a qualified type name. The existing
same-named function binding inside a struct is also recognized as a constructor;
`new Name = { ... };` is the explicit constructor spelling above.
