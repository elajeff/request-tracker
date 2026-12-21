import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { csrfHeaders, expand, loginApi, loginUi, mutate, signIn } from './auth.js';

const mailpit = 'http://mailpit:8025/api/v1';

test('a requester with an email gets mail when support comments and changes the status', async ({ page, request }) => {
  const username = `mail-${randomUUID().slice(0, 8)}`;
  const email = `${username}@example.com`;
  const password = `first-${randomUUID()}`;
  const title = `${username} printer is offline`;
  await loginApi(request);
  const account = await request.post('/api/accounts', {
    headers: await csrfHeaders(request), data: { username, role: 'REQUESTER', password, email },
  });
  expect(account.status()).toBe(201);

  await signIn(page, username, password);
  const form = page.getByRole('complementary', { name: 'Create request' });
  await form.getByRole('textbox', { name: /^Title/ }).fill(title);
  await form.getByRole('textbox', { name: /^Description/ }).fill('Nothing prints since this morning');
  const created = await mutate(page, 'POST', '/api/requests',
    () => form.getByRole('button', { name: 'Create request', exact: true }).click());
  const card = page.getByRole('article', { name: title, exact: true });
  await expect(card.getByText(/^Respond by /)).toBeVisible();
  await page.getByRole('button', { name: 'Sign out' }).click();

  await loginUi(page);
  await page.getByRole('searchbox', { name: 'Search requests' }).fill(title);
  await expand(card);
  await card.getByText('Comments', { exact: true }).click();
  await card.getByRole('textbox', { name: 'New comment' }).fill('Restart the printer and try again');
  await mutate(page, 'POST', `/api/requests/${created.id}/comments`,
    () => card.getByRole('button', { name: 'Add comment' }).click());
  await expect(card.getByText(/^Respond by /)).toHaveCount(0);
  await card.getByRole('combobox', { name: /^Status for / }).selectOption('IN_PROGRESS');
  await mutate(page, 'PATCH', `/api/requests/${created.id}/status`,
    () => card.getByRole('button', { name: /^Save status for / }).click());

  // The backend sends queued emails every 10 seconds.
  const inbox = async () => (await request.get(`${mailpit}/search`, { params: { query: `to:${email}` } })).json();
  await expect.poll(async () => (await inbox()).messages.length, { timeout: 30_000 }).toBe(2);
  const { messages } = await inbox();
  const texts = [];
  for (const message of messages) {
    expect(message.Subject).toBe(`Update on your request: ${title}`);
    texts.push((await (await request.get(`${mailpit}/message/${message.ID}`)).json()).Text);
  }
  expect(texts.join('\n')).toContain('Restart the printer and try again');
  expect(texts.join('\n')).toContain('to in progress');
});
