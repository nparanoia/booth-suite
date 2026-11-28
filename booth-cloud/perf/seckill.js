import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const TOKEN = __ENV.TOKEN || '';
const SECKILL_SKU_ID = __ENV.SECKILL_SKU_ID || '1';
const ADDRESS_ID = Number(__ENV.ADDRESS_ID || '1');

export const queuedRate = new Rate('seckill_queued_ok');

export const options = {
  vus: Number(__ENV.VUS || '20'),
  duration: __ENV.DURATION || '15s',
  thresholds: {
    http_req_duration: ['p(95)<500'],
  },
};

export default function () {
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${TOKEN}`,
  };

  const pathRes = http.post(`${BASE_URL}/trade/app/seckill/${SECKILL_SKU_ID}/path`, null, { headers });
  const pathOk = check(pathRes, {
    'path status 200 or 429': (r) => r.status === 200 || r.status === 429,
  });
  if (!pathOk || pathRes.status !== 200) {
    sleep(0.1);
    return;
  }

  const path = pathRes.json('data');
  if (!path) {
    sleep(0.1);
    return;
  }

  const buyRes = http.post(
    `${BASE_URL}/trade/app/seckill/${SECKILL_SKU_ID}/orders`,
    JSON.stringify({ path, quantity: 1, addressId: ADDRESS_ID }),
    { headers },
  );

  check(buyRes, {
    'buy accepted or cleanly rejected': (r) => r.status === 200 || r.status === 400 || r.status === 429,
  });

  if (buyRes.status === 200 && buyRes.json('code') === 0) {
    const requestId = buyRes.json('data');
    queuedRate.add(Boolean(requestId));
    if (requestId) {
      sleep(0.2);
      const pollRes = http.get(`${BASE_URL}/trade/app/seckill/results/${requestId}`, { headers });
      check(pollRes, {
        'result query ok': (r) => r.status === 200,
      });
    }
  } else {
    queuedRate.add(false);
  }
}
