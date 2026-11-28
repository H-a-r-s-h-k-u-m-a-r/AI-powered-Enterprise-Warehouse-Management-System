import re
from typing import Annotated, Literal

import sqlglot
from pydantic import Field, StringConstraints, model_validator
from sqlglot import exp
from sqlglot.errors import SqlglotError

from .contracts import StrictModel


Identifier = Annotated[str, StringConstraints(pattern=r"^[a-z][a-z0-9_]{0,62}$")]
SqlText = Annotated[str, StringConstraints(min_length=1, max_length=4000)]
Comparison = Literal["EQ", "NEQ", "GT", "GTE", "LT", "LTE"]
COMPARISONS = {exp.EQ: "EQ", exp.NEQ: "NEQ", exp.GT: "GT", exp.GTE: "GTE", exp.LT: "LT", exp.LTE: "LTE"}


class SqlInput(StrictModel):
    sql: SqlText


class Filter(StrictModel):
    column: Identifier
    operation: Comparison
    parameter: Identifier


class Ordering(StrictModel):
    column: Identifier
    descending: bool


class QueryPlan(StrictModel):
    relation: Identifier
    columns: Annotated[list[Identifier], Field(max_length=12)]
    count: bool
    filters: Annotated[list[Filter], Field(max_length=4)]
    order: Annotated[list[Ordering], Field(max_length=2)]
    limit: Annotated[int, Field(ge=1, le=50)]


class Relation(StrictModel):
    name: Identifier
    columns: Annotated[list[Identifier], Field(min_length=1, max_length=12)]
    description: Annotated[str, StringConstraints(max_length=260)]


class ProposalInput(StrictModel):
    question: Annotated[str, StringConstraints(min_length=1, max_length=240)]
    relations: Annotated[list[Relation], Field(min_length=1, max_length=3)]
    parameter: Identifier | None = None
    filter_column: Identifier | None = None

    @model_validator(mode="after")
    def complete_filter(self):
        if (self.parameter is None) != (self.filter_column is None):
            raise ValueError("incomplete named filter")
        if self.filter_column and any(self.filter_column not in relation.columns for relation in self.relations):
            raise ValueError("unknown filter column")
        return self


class Draft(StrictModel):
    sql: SqlText
    interpretation: Annotated[str, StringConstraints(max_length=180)]
    explanation: Annotated[str, StringConstraints(max_length=260)]
    assumptions: Annotated[list[Annotated[str, StringConstraints(max_length=120)]], Field(max_length=3)]


class ExplanationInput(StrictModel):
    relation: Relation
    outcome: Literal["NO_RESULT_ROWS", "RESULT_ROWS_OBSERVED"]


class Explanation(StrictModel):
    interpretation: Annotated[str, StringConstraints(max_length=260)]
    next_checks: Annotated[list[Annotated[str, StringConstraints(max_length=140)]], Field(max_length=3)]


SQL_PROMPT = (
    "Generate one PostgreSQL SELECT for the supplied sanitized question and approved diagnostics metadata. "
    "Use exactly one of the supplied, fully-qualified FROM targets and explicitly named unquoted columns. "
    "Every FROM target uses the diagnostics schema, never public. "
    "For count questions use only COUNT(*) without an alias. Use LIMIT 50 or less. "
    "Optional filters use only comparisons joined by AND. Use the supplied :parameter if one is present "
    "and filter on the equivalent status, kind or code column. Never use literal values in filters. "
    "Return plain SQL in the sql property, without markdown. Do not use joins, subqueries, aliases, comments, OR, WITH or any other functions. "
    "Explain the read briefly without inventing results or guessing missing filters."
)


def proposal_instructions(item: ProposalInput) -> str:
    targets = ", ".join("diagnostics." + relation.name for relation in item.relations)
    required = f" Include WHERE {item.filter_column} = :{item.parameter}." if item.parameter else " Omit WHERE."
    return SQL_PROMPT + f" The allowed exact FROM target names are {targets}." + required
EXPLANATION_PROMPT = (
    "Explain only what the approved diagnostic projection and supplied observation allow an operator to infer. "
    "Observation describes returned rows, not physical quantities or proof of a root cause. "
    "Return bounded, tentative interpretations and possible checks. Do not invent row values or propose mutations."
)


class UnsupportedSql(ValueError):
    pass


def shape(node, expected, allowed):
    if type(node) is not expected or any(
        key not in allowed and value is not None and value is not False and value != []
        for key, value in node.args.items()
    ):
        raise UnsupportedSql()
    return node


def identifier(node):
    shape(node, exp.Identifier, {"this", "quoted"})
    if node.args.get("quoted") or not re.fullmatch("[a-z][a-z0-9_]{0,62}", node.name.lower()):
        raise UnsupportedSql()
    return node.name.lower()


def column(node):
    return identifier(shape(node, exp.Column, {"this"}).this)


def filters(node):
    if type(node) is exp.And:
        shape(node, exp.And, {"this", "expression"})
        return filters(node.this) + filters(node.expression)
    operator = COMPARISONS.get(type(node))
    if operator is None:
        raise UnsupportedSql()
    shape(node, type(node), {"this", "expression"})
    param = shape(node.expression, exp.Placeholder, {"this"}).name
    return [Filter(column=column(node.this), operation=operator, parameter=param)]


def parse_select(text: str) -> QueryPlan:
    if any(marker in text for marker in ("--", "/*", "\0")) or len(text) > 4000:
        raise UnsupportedSql()
    try:
        statements = sqlglot.parse(text, read="postgres")
        if len(statements) != 1:
            raise UnsupportedSql()
        query = shape(statements[0], exp.Select, {"expressions", "from_", "where", "order", "limit"})
        if sum(1 for _ in query.walk()) > 140:
            raise UnsupportedSql()
        relation = shape(shape(query.args.get("from_"), exp.From, {"this"}).this, exp.Table, {"this", "db"})
        if identifier(relation.args.get("db")) != "diagnostics":
            raise UnsupportedSql()
        selected = query.expressions
        count = len(selected) == 1 and type(selected[0]) is exp.Count
        if count:
            shape(shape(selected[0], exp.Count, {"this", "big_int"}).this, exp.Star, set())
        fields = [] if count else [column(item) for item in selected]
        if len(fields) != len(set(fields)) or not (count or fields):
            raise UnsupportedSql()
        where = query.args.get("where")
        conditions = filters(shape(where, exp.Where, {"this"}).this) if where is not None else []
        ordering = []
        if order := query.args.get("order"):
            for entry in shape(order, exp.Order, {"expressions"}).expressions:
                shape(entry, exp.Ordered, {"this", "desc", "nulls_first"})
                descending = entry.args.get("desc") is True
                if entry.args.get("nulls_first") != descending or count:
                    raise UnsupportedSql()
                ordering.append(Ordering(column=column(entry.this), descending=descending))
        limit = 50
        if clause := query.args.get("limit"):
            value = shape(shape(clause, exp.Limit, {"expression"}).expression, exp.Literal, {"this", "is_string"})
            if value.is_string or not re.fullmatch("[0-9]{1,2}", value.name):
                raise UnsupportedSql()
            limit = int(value.name)
        return QueryPlan(relation=identifier(relation.this), columns=fields, count=count,
                         filters=conditions, order=ordering, limit=limit)
    except (SqlglotError, ValueError, RecursionError):
        raise UnsupportedSql() from None
