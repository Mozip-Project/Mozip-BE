import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate, Trend } from 'k6/metrics';

const fixture = JSON.parse(open('./results/fixture.json'));
if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(fixture.baseUrl)) throw new Error('Local isolated target required');
const scenario = __ENV.SCENARIO || 'search';
const failures = new Rate('operation_errors');
const latency = new Trend('operation_duration', true);
export const options = {
  vus: Number(__ENV.VUS || 1), duration: __ENV.DURATION || '30s',
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  thresholds: { operation_errors: ['rate==0'], http_req_failed: ['rate==0'] },
};

export default function () {
  let query, variables, token, field;
  if (scenario === 'search') {
    field = 'postings';
    query = 'query($keyword:String!){postings(filter:{keyword:$keyword},size:20){items{id title organization{name school{name}}}}}';
    variables = {keyword: 'KUSITMS'};
  } else if (scenario === 'save') {
    field = 'saveApplicationDraft';
    query = 'mutation($id:ID!,$input:ApplicationInput!){saveApplicationDraft(postingId:$id,input:$input){id status answers{content}}}';
    variables = {id: fixture.postingId, input: {positionId:fixture.positionId, answers:[{questionId:fixture.questionId,content:'Synthetic answer '+__ITER}]}};
    token = fixture.tokens[__VU-1];
    if (!token) throw new Error('VUs exceed isolated fixture users');
  } else if (scenario === 'evaluation') {
    field = 'docEvaluationApplications';
    query = 'query($id:ID!,$page:Int!){docEvaluationApplications(postingId:$id,page:$page){rows{application{id user{name school{name}} position{name} answers{content question{title}}}}}}';
    variables = {id:fixture.reviewPostingId,page:(__ITER % 50)+1};
    token = fixture.operatorToken;
  } else throw new Error('Unknown scenario');
  const response = http.post(fixture.baseUrl+'/graphql', JSON.stringify({query,variables}), {
    headers: {'Content-Type':'application/json', ...(token ? {Cookie:'access_token='+token} : {})},
    tags:{operation:scenario}, timeout:'15s',
  });
  let body;
  try { body=response.json(); } catch (_) { body={}; }
  const ok=check(response, {'GraphQL operation succeeds': r=>r.status===200 && !body.errors?.length && body.data?.[field]!=null});
  failures.add(!ok); latency.add(response.timings.duration);
  sleep(0.1);
}

export function handleSummary(data) {
  return {[__ENV.SUMMARY || './results/summary.json']:JSON.stringify({scenario,vus:options.vus,duration:options.duration,...data},null,2)};
}
