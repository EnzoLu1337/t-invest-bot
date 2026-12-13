import assert from 'node:assert/strict';
import { test } from 'node:test';
import { hasCaptchaForm, hasCaptchaPayload } from '../src/captcha.js';

test('finds visible CAPTCHA control on search form', () => {
  assert.equal(hasCaptchaForm([{ visible: true, id: 'captcha-widget' }]), true);
  assert.equal(hasCaptchaForm([{ visible: false, id: 'captcha-widget' }]), false);
  // A match by iframe src or data-sitekey need not carry an id or a class.
  assert.equal(hasCaptchaForm([{ visible: true, id: '', className: '', name: '' }]), true);
});

test('detects CAPTCHA marker or challenge text in response envelope', () => {
  assert.equal(hasCaptchaPayload({ status: 'success', data: { itemList: [] }, captcha: true }), true);
  assert.equal(hasCaptchaPayload({ status: 'success', errors: ['CAPTCHA required'], data: { itemList: [] } }), true);
  assert.equal(hasCaptchaPayload({ status: 'success', errors: [], data: { itemList: [] } }), false);
});
