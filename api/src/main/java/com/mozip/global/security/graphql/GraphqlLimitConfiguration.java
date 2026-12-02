package com.mozip.global.security.graphql;

import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.graphql.server.WebGraphQlInterceptor;

import graphql.GraphqlErrorBuilder;
import graphql.analysis.MaxQueryComplexityInstrumentation;
import graphql.execution.AbortExecutionException;
import graphql.schema.GraphQLTypeUtil;

@Configuration
public class GraphqlLimitConfiguration {

	@Bean
	GraphqlBudgetInstrumentation graphqlBudgetInstrumentation(GraphqlLimitProperties limits) {
		return new GraphqlBudgetInstrumentation(limits);
	}

	@Bean
	MaxQueryComplexityInstrumentation queryComplexityInstrumentation(GraphqlLimitProperties limits) {
		return new MaxQueryComplexityInstrumentation(limits.complexity(), (environment, childComplexity) -> {
			int multiplier = 1;
			if (GraphQLTypeUtil.isList(GraphQLTypeUtil.unwrapNonNull(environment.getFieldDefinition().getType()))) {
				multiplier = 10;
				for (String argument : List.of("first", "size", "limit")) {
					if (environment.getArguments().get(argument) instanceof Number n) {
						multiplier = Math.max(1, Math.min(n.intValue(), limits.complexity()));
					}
				}
			}
			return (int)Math.min(limits.complexity() + 1L, 1L + (long)multiplier * childComplexity);
		}, info -> { throw rejected("COMPLEXITY"); });
	}

	@Bean
	WebGraphQlInterceptor documentSizeInterceptor(GraphqlLimitProperties limits) {
		return (request, chain) -> {
			if (request.getDocument().length() > limits.documentCharacters()) {
				request.configureExecutionInput((input, builder) -> builder.query("{ __typename }").build());
				return chain.next(request).map(response -> response.transform(builder ->
					builder.data(null).errors(List.of(error("DOCUMENT_SIZE"))).build()));
			}
			return chain.next(request);
		};
	}

	static graphql.GraphQLError error(String reason) {
		return GraphqlErrorBuilder.newError().message("GraphQL 요청 한도를 초과했습니다.")
			.errorType(graphql.ErrorType.ValidationError)
			.extensions(Map.of("code", "COMMON_400", "reason", "QUERY_LIMIT_" + reason)).build();
	}

	static AbortExecutionException rejected(String reason) {
		return new AbortExecutionException(List.of(error(reason)));
	}
}
