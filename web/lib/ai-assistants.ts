// How to use Book A Space from an AI assistant, over the API's MCP endpoint (see "Using it from an AI assistant" in the README), in one place:
// the questions on the home page and the guide in the app read it.
//
// Only assistants that can sign in to the hosted version are here. Clerk lets them introduce themselves with a client ID metadata document, and
// dynamic client registration is off, so one that only knows the latter (Gemini, when this was written) is turned away.

export interface AssistantStep {
  text: string
  /** What to copy for it: the address, or a command */
  code?: string
}

export interface Assistant {
  name: string
  steps: AssistantStep[]
  /** What else to know, such as who is allowed to add it */
  note?: string
}

/** The assistants people are told how to connect, and how. `address` is that of the MCP endpoint. */
export function assistantsFor(address: string): Assistant[] {
  return [
    {
      name: 'Claude',
      steps: [
        { text: 'On claude.ai or in the desktop app, open Customize, then Connectors.' },
        { text: 'Select Add, then Add custom connector, and paste this address:', code: address },
        { text: 'Select Continue, keep the sign-in settings it detects, then select Add.' },
        { text: 'Select Connect and sign in with your Book A Space account.' },
      ],
      note: 'On a Team or Enterprise plan, an owner first adds it under Organization settings, Connectors. You then connect it from your own list of connectors.',
    },
    {
      name: 'ChatGPT',
      steps: [
        { text: 'On chatgpt.com in a browser, open Plugins, select the plus button, then Add custom MCP server.' },
        { text: 'Name it Book A Space, and paste this address as the server URL:', code: address },
        { text: 'Choose OAuth for authentication, accept the risk warning, then select Create as a plugin.' },
        { text: 'Install the plugin and sign in with your Book A Space account.' },
        { text: 'Start a new chat, type @ and choose Book A Space.' },
      ],
      note: 'Whether you can add one depends on your plan. In a company or school workspace, an admin may have to do it.',
    },
    {
      name: 'Claude Code',
      steps: [
        { text: 'Run this command in a terminal:', code: `claude mcp add --transport http --scope user bookaspace ${address}` },
        { text: 'Start Claude Code, enter /mcp and choose bookaspace.' },
        { text: 'Sign in with your Book A Space account in the browser window that opens.' },
      ],
    },
    {
      name: 'VS Code',
      steps: [
        { text: 'Open the Command Palette and run MCP: Add Server.' },
        { text: 'Choose HTTP, and paste this address:', code: address },
        { text: 'Enter bookaspace as the server ID, and choose where to save it.' },
        { text: 'Trust the server when VS Code asks, and sign in with your Book A Space account in the browser.' },
      ],
    },
  ]
}

/** The steps as one text, for the structured data that search engines read. */
export function stepsAsText({ steps, note }: Pick<Assistant, 'steps' | 'note'>): string {
  const numbered = steps.map((step, index) => `${index + 1}. ${step.text}${step.code ? ` ${step.code}` : ''}`)
  return [...numbered, ...(note ? [note] : [])].join('\n')
}
