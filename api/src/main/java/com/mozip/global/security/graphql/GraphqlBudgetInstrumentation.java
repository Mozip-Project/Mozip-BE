package com.mozip.global.security.graphql;

import java.util.Map;

import graphql.ExecutionResult;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.SelectionSet;

import lombok.RequiredArgsConstructor;

// 검증이 끝난 선택 operation만 순회하며 fragment를 펼칠 때마다 비용을 누적한다.
@RequiredArgsConstructor
public class GraphqlBudgetInstrumentation extends SimplePerformantInstrumentation {

	private final GraphqlLimitProperties limits;

	@Override
	public InstrumentationContext<ExecutionResult> beginExecuteOperation(
		InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
		var context = parameters.getExecutionContext();
		count(context.getOperationDefinition().getSelectionSet(), context.getFragmentsByName(), 0, 0, new int[3]);
		return null;
	}

	private void count(SelectionSet selections, Map<String, FragmentDefinition> fragments, int depth, int hops, int[] budget) {
		if (selections == null) return;
		if (hops > 100) throw GraphqlLimitConfiguration.rejected("FRAGMENTS");
		for (var selection : selections.getSelections()) {
			if (++budget[2] > limits.fields() * 4L) throw GraphqlLimitConfiguration.rejected("FIELDS");
			if (selection instanceof Field field) {
				if (++budget[0] > limits.fields()) throw GraphqlLimitConfiguration.rejected("FIELDS");
				if (depth + 1 > limits.depth()) throw GraphqlLimitConfiguration.rejected("DEPTH");
				if (field.getAlias() != null && ++budget[1] > limits.aliases()) {
					throw GraphqlLimitConfiguration.rejected("ALIASES");
				}
				count(field.getSelectionSet(), fragments, depth + 1, hops + 1, budget);
			} else if (selection instanceof FragmentSpread spread) {
				count(fragments.get(spread.getName()).getSelectionSet(), fragments, depth, hops + 1, budget);
			} else if (selection instanceof InlineFragment fragment) {
				count(fragment.getSelectionSet(), fragments, depth, hops + 1, budget);
			}
		}
	}
}
