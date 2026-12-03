package com.mozip.global.security.graphql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import graphql.GraphQL;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;

class GraphqlBudgetTest {
	private final AtomicInteger calls = new AtomicInteger();

	private GraphQL graph(int depth, int aliases, int complexity) {
		var schema = new SchemaGenerator().makeExecutableSchema(
			new SchemaParser().parse("type Query { node: Node list(size: Int): [Node] } type Node { id: ID child: Node }"),
			RuntimeWiring.newRuntimeWiring().type("Query", builder -> builder.dataFetcher("node", env -> {
				calls.incrementAndGet(); return Map.of("id", "1");
			})).build());
		var limits = new GraphqlLimitProperties(depth, complexity, aliases, 100, 1000);
		return GraphQL.newGraphQL(schema).instrumentation(new ChainedInstrumentation(
			new GraphqlBudgetInstrumentation(limits),
			new GraphqlLimitConfiguration().queryComplexityInstrumentation(limits))).build();
	}

	@Test @DisplayName("깊이 경계에서는 실행하고 초과하면 데이터 조회 전에 거부한다")
	void depth() {
		var gql = graph(2, 10, 1000);
		assertThat(gql.execute("{ node { id } }").getErrors()).isEmpty();
		assertThat(gql.execute("{ node { child { id } } }").getErrors())
			.anySatisfy(error -> assertThat(error.getExtensions()).containsEntry("reason", "QUERY_LIMIT_DEPTH"));
		assertThat(calls.get()).isEqualTo(1);
	}

	@Test @DisplayName("fragment에 숨긴 별칭도 펼쳐서 합산한다")
	void aliasesInFragments() {
		var result = graph(10, 2, 1000).execute("{ ...F c:node { id } } fragment F on Query { a:node {id} b:node {id} }");
		assertThat(result.getErrors()).anySatisfy(error ->
			assertThat(error.getExtensions()).containsEntry("reason", "QUERY_LIMIT_ALIASES"));
		assertThat(calls.get()).isZero();
	}

	@Test @DisplayName("변수로 전달한 목록 크기도 복잡도 계산에 포함한다")
	void variables() {
		var input = graphql.ExecutionInput.newExecutionInput()
			.query("query($n:Int){list(size:$n){id child{id}}}").variables(Map.of("n", 100)).build();
		assertThat(graph(10, 10, 50).execute(input).getErrors()).anySatisfy(error ->
			assertThat(error.getExtensions()).containsEntry("reason", "QUERY_LIMIT_COMPLEXITY"));
	}

	@Test @DisplayName("introspection 쿼리는 깊이와 복잡도가 좁아도 거부하지 않는다 (GraphiQL 스키마 조회)")
	void introspection() {
		var result = graph(1, 1, 1).execute("""
			{ __schema { types { name fields { name type { name ofType { name ofType { name } } } } } } }
			""");
		assertThat(result.getErrors()).isEmpty();
	}
}
