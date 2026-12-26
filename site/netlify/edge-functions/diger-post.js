// Netlify Forms takes a form posted to any address; the only door is the checked one (basin-form.js). /operator is the demo server.
export default () => new Response('Not allowed', { status: 405 });
export const config = { path: '/*', excludedPath: ['/basin-tesekkur', '/operator', '/operator/*'], method: 'POST' };
