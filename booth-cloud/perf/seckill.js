import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const TOKEN = __ENV.TOKEN || '';
const SECKILL_SKU_ID = __ENV.SECKILL_SKU_ID || '1';
const ADDRESS_ID = Number(__ENV.ADDRESS_ID || '1');
const USERS = __ENV.USERS_FILE ? JSON.parse(open(__ENV.USERS_FILE)) : null;

export const queuedRate = new Rate('seckill_queued_ok');
export const queuedCount = new Counter('seckill_queued_count');
export const limited429Count = new Counter('seckill_limited_429');
export const soldOutCount = new Counter('seckill_sold_out');
export const userLimitCount = new Counter('seckill_user_limit');
export const server5xxCount = new Counter('seckill_server_5xx');

export const options = {
  vus: Number(__ENV.VUS || '20'),
  duration: __ENV.DURATION || '15s',
  thresholds: {
    http_req_duration: ['p(95)<500'],
    seckill_server_5xx: ['count==0'],
  },
};

function currentUser() {
  if (USERS && USERS.length > 0) {
    return USERS[(__VU - 1) % USERS.length];
  }
  return { token: TOKEN, addressId: ADDRESS_ID };
}

function safeJson(res, field) {
  try {
    return res.json(field);
  } catch (_) {
    return null;
  }
}

export default function () {
  const user = currentUser();
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${user.token}`,
  };

  const pathRes = http.post(`${BASE_URL}/trade/app/seckill/${SECKILL_SKU_ID}/path`, null, { headers });
  if (pathRes.status >= 500) {
    server5xxCount.add(1);
  }
  if (pathRes.status === 429) {
    limited429Count.add(1);
    sleep(0.05);
    return;
  }
  const pathOk = check(pathRes, {
    'path status 200 or 429': (r) => r.status === 200 || r.status === 429,
  });
  if (!pathOk || pathRes.status !== 200) {
    sleep(0.05);
    return;
  }

  const path = safeJson(pathRes, 'data');
  if (!path) {
    sleep(0.05);
    return;
  }

  const buyRes = http.post(
    `${BASE_URL}/trade/app/seckill/${SECKILL_SKU_ID}/orders`,
    JSON.stringify({ path, quantity: 1, addressId: user.addressId }),
    { headers },
  );

  if (buyRes.status >= 500) {
    server5xxCount.add(1);
  } else if (buyRes.status === 429) {
    limited429Count.add(1);
  }

  check(buyRes, {
    'buy accepted or cleanly rejected': (r) => r.status === 200 || r.status === 400 || r.status === 429,
  });

  const code = safeJson(buyRes, 'code');
  if (buyRes.status === 200 && code === 0) {
    const requestId = safeJson(buyRes, 'data');
    queuedRate.add(Boolean(requestId));
    if (requestId) {
      queuedCount.add(1);
      sleep(0.1);
      const pollRes = http.get(`${BASE_URL}/trade/app/seckill/results/${requestId}`, { headers });
      if (pollRes.status >= 500) {
        server5xxCount.add(1);
      }
      check(pollRes, {
        'result query ok': (r) => r.status === 200,
      });
    }
  } else {
    queuedRate.add(false);
    if (code === 30505) {
      soldOutCount.add(1);
    } else if (code === 30504) {
      userLimitCount.add(1);
    }
  }
}
