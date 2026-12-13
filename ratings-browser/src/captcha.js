const CAPTCHA_MARKER = /captcha|капч|робот/i;
const CAPTCHA_TEXT = /captcha|капч|проверка что вы не робот/i;

export function hasCaptchaForm(nodes) {
  // The browser has already selected challenge controls, including unnamed frames.
  return nodes.some((node) => node.visible);
}

export function hasCaptchaPayload(value) {
  if (typeof value === 'string') return CAPTCHA_TEXT.test(value);
  if (!value || typeof value !== 'object') return false;
  if (Array.isArray(value)) return value.some(hasCaptchaPayload);
  return Object.entries(value).some(([key, child]) => CAPTCHA_MARKER.test(key)
    || (typeof child === 'string' && CAPTCHA_TEXT.test(child))
    || hasCaptchaPayload(child));
}
